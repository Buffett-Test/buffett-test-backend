package com.buffetttest.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Admin-chat commands by {@code getUpdates} long polling (backend #50), on one dedicated thread. Off unless
 * {@code telegram.admin-bot.polling-enabled} is true: only one process may poll a bot at a time.
 * <p>
 * A command runs at most once. Each update is recorded ({@link AdminBotUpdates}) before anything is done with it, and
 * an update already recorded is skipped, so neither a repeated delivery nor a restart (even one between recording and
 * running) runs it again. A command lost that way is checked with {@code /status} and sent again by the admin.
 * <p>
 * Only text messages in the admin chat ({@code telegram.admin-chat-id}) from a member who is not a bot reach
 * {@link AdminCommands}: the admin chat is private and holds only admins. {@code telegram.admin-user-ids}, when set,
 * narrows this to the listed members. Everything else is recorded as ignored and gets no
 * answer. A command older than {@code telegram.admin-bot.stale-after} (left while polling was off) is not run.
 */
@Component
class AdminBotPoller implements SmartLifecycle {

	private static final Logger log = LoggerFactory.getLogger(AdminBotPoller.class);

	/** Waits between polls after a failure, so a broken bot does not spin. */
	record Backoff(Duration retry, Duration conflict, Duration refused) {}

	/** Sleeps between polls; a test replaces it. */
	interface Sleeper {
		void sleep(Duration duration) throws InterruptedException;
	}

	private final TelegramClient telegram;
	private final AdminBotUpdates updates;
	private final ObjectProvider<AdminCommands> commands;
	private final boolean enabled;
	private final String adminChat;
	private final String adminUsers;
	private final Duration wait;
	private final Duration staleAfter;
	private final Backoff backoff;
	private final Clock clock;
	private final Sleeper sleeper;

	private volatile Thread thread;
	private volatile boolean running;
	private OptionalLong offset = OptionalLong.empty();
	private long chatId;
	private Set<Long> userIds = Set.of();
	private AdminCommands handler;

	@Autowired
	AdminBotPoller(TelegramClient telegram, AdminBotUpdates updates, ObjectProvider<AdminCommands> commands,
			@Value("${telegram.admin-bot.polling-enabled:false}") boolean enabled,
			@Value("${telegram.admin-chat-id:}") String adminChat,
			@Value("${telegram.admin-user-ids:}") String adminUsers,
			@Value("${telegram.admin-bot.wait:PT50S}") Duration wait,
			@Value("${telegram.admin-bot.stale-after:PT5M}") Duration staleAfter) {
		this(telegram, updates, commands, enabled, adminChat, adminUsers, wait, staleAfter,
				new Backoff(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofMinutes(5)), Clock.systemUTC(),
				duration -> Thread.sleep(duration));
	}

	AdminBotPoller(TelegramClient telegram, AdminBotUpdates updates, ObjectProvider<AdminCommands> commands,
			boolean enabled, String adminChat, String adminUsers, Duration wait, Duration staleAfter, Backoff backoff,
			Clock clock, Sleeper sleeper) {
		this.telegram = telegram;
		this.updates = updates;
		this.commands = commands;
		this.enabled = enabled;
		this.adminChat = adminChat == null ? "" : adminChat.trim();
		this.adminUsers = adminUsers == null ? "" : adminUsers.trim();
		this.wait = wait;
		this.staleAfter = staleAfter;
		this.backoff = backoff;
		this.clock = clock;
		this.sleeper = sleeper;
	}

	/**
	 * Checks the settings and the handler; false (with the reason logged) when polling must not run. Polling is off
	 * by default, and on with a missing setting it stays off rather than take commands it cannot check or run.
	 */
	boolean prepare() {
		if (!enabled) {
			log.info("Admin bot polling is off (telegram.admin-bot.polling-enabled)");
			return false;
		}
		String missing = !telegram.configured() ? "TELEGRAM_BOT_TOKEN"
				: adminChat.isEmpty() ? "TELEGRAM_ADMIN_CHAT_ID" : null;
		if (missing != null) {
			log.error("Admin bot polling is on but {} is empty: not polling", missing);
			return false;
		}
		try {
			chatId = Long.parseLong(adminChat);
			userIds = Arrays.stream(adminUsers.split(",")).map(String::trim).filter(id -> !id.isEmpty())
					.map(Long::valueOf).collect(Collectors.toUnmodifiableSet());
		} catch (NumberFormatException ex) {
			log.error("Admin bot polling is on but the admin chat or user IDs are not numbers: not polling");
			return false;
		}
		handler = commands.getIfAvailable();
		if (handler == null) {
			log.error("Admin bot polling is on but no command handler exists: not polling");
			return false;
		}
		offset = next(updates.lastUpdateId());
		return true;
	}

	@Override
	public void start() {
		if (running || !prepare()) {
			return;
		}
		running = true;
		thread = Thread.ofPlatform().name("admin-bot-poller").daemon().start(this::loop);
		log.info("Admin bot polling started; commands from {}", userIds.isEmpty() ? "every member of the admin chat"
				: userIds.size() + " listed member(s) of the admin chat");
	}

	@Override
	public void stop() {
		running = false;
		Thread current = thread;
		if (current != null) {
			current.interrupt();
			try {
				current.join(Duration.ofSeconds(5));
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			thread = null;
		}
	}

	@Override
	public boolean isRunning() {
		return running;
	}

	private void loop() {
		while (running && !Thread.currentThread().isInterrupted()) {
			try {
				Duration pause = pollOnce();
				if (!pause.isZero()) {
					sleeper.sleep(pause);
				}
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			} catch (RuntimeException ex) {
				log.error("Admin bot poll stopped ({}); polling again", ex.getClass().getSimpleName());
				try {
					sleeper.sleep(backoff.retry());
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
				}
			}
		}
		running = false;
	}

	/**
	 * One long poll and the updates it brought, oldest first; returns how long to wait before the next poll. An
	 * update that could not be recorded stops the round, and the offset stays on it so Telegram delivers it again.
	 */
	Duration pollOnce() {
		return switch (telegram.getUpdates(offset, wait)) {
			case TelegramClient.Updates polled -> {
				List<JsonNode> ordered = polled.updates().stream()
						.filter(update -> update.path("update_id").canConvertToLong())
						.sorted(Comparator.comparingLong(update -> update.path("update_id").asLong())).toList();
				for (JsonNode update : ordered) {
					take(update);
					offset = OptionalLong.of(update.path("update_id").asLong() + 1);
				}
				yield Duration.ZERO;
			}
			case TelegramClient.Conflict conflict -> {
				log.error("Another getUpdates or a webhook is active for this bot (HTTP 409): not taking commands");
				yield backoff.conflict();
			}
			case TelegramClient.Refused refused -> {
				log.error("Telegram refused getUpdates (HTTP {}): check the bot token", refused.httpStatus());
				yield backoff.refused();
			}
			case TelegramClient.RetryPoll retry -> {
				log.warn("Admin bot poll failed ({}); polling again", retry.reason());
				yield retry.after().compareTo(backoff.retry()) > 0 ? retry.after() : backoff.retry();
			}
		};
	}

	private void take(JsonNode update) {
		long updateId = update.path("update_id").asLong();
		AdminCommands.Message message = adminMessage(update);
		AdminBotUpdates.Outcome outcome = message == null ? AdminBotUpdates.Outcome.IGNORED
				: message.sentAt().isBefore(clock.instant().minus(staleAfter)) ? AdminBotUpdates.Outcome.STALE
				: AdminBotUpdates.Outcome.ACCEPTED;
		if (!updates.take(updateId, outcome, OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC))) {
			log.info("Admin bot update {} was taken before; not run again", updateId);
			return;
		}
		if (outcome == AdminBotUpdates.Outcome.STALE) {
			log.warn("Admin bot update {} is older than {}; not run", updateId, staleAfter);
		}
		if (outcome != AdminBotUpdates.Outcome.ACCEPTED) {
			return;
		}
		try {
			handler.handle(message);
		} catch (RuntimeException ex) {
			// Recorded already: it is not run again. The admin checks with /status.
			log.error("Admin command of update {} failed ({})", updateId, ex.getClass().getSimpleName());
		}
	}

	/** The admin's text message, or null for anything else. */
	private AdminCommands.Message adminMessage(JsonNode update) {
		JsonNode message = update.get("message");
		if (message == null || !message.path("text").isString() || !message.path("date").canConvertToLong()) {
			return null;
		}
		JsonNode chat = message.path("chat").path("id");
		JsonNode from = message.path("from");
		if (!chat.canConvertToLong() || chat.asLong() != chatId || !from.path("id").canConvertToLong()
				|| from.path("is_bot").asBoolean(false) || !allowed(from.path("id").asLong())) {
			return null;
		}
		return new AdminCommands.Message(update.path("update_id").asLong(), chatId, from.path("id").asLong(),
				message.path("text").asString(), Instant.ofEpochSecond(message.path("date").asLong()));
	}

	/** Every member of the admin chat, or only the listed ones when telegram.admin-user-ids is set. */
	private boolean allowed(long userId) {
		return userIds.isEmpty() || userIds.contains(userId);
	}

	private static OptionalLong next(OptionalLong last) {
		return last.isPresent() ? OptionalLong.of(last.getAsLong() + 1) : OptionalLong.empty();
	}
}
