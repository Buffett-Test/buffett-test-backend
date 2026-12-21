package com.buffetttest.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import tools.jackson.databind.JsonNode;

/**
 * B08-01: who may give a command, and that a command runs at most once across repeated deliveries and restarts.
 * Telegram is a Mockito double and the update record an in-memory stand-in for V3; nothing reaches Telegram.
 */
@Timeout(20)
class AdminBotPollerTest {

	private static final long CHAT = -1001234L;
	private static final long ADMIN = 111L;
	private static final Instant NOW = Instant.parse("2026-12-21T01:00:00Z");
	private static final AdminBotPoller.Backoff BACKOFF = new AdminBotPoller.Backoff(Duration.ofSeconds(5),
			Duration.ofSeconds(30), Duration.ofMinutes(5));

	private final TelegramClient telegram = mock(TelegramClient.class);
	private final MemoryUpdates store = new MemoryUpdates();
	private final List<AdminCommands.Message> handled = new CopyOnWriteArrayList<>();

	@BeforeEach
	void configuredBot() {
		when(telegram.configured()).thenReturn(true);
	}

	private AdminBotPoller poller(boolean enabled, String users, AdminCommands commands) {
		StaticListableBeanFactory beans = new StaticListableBeanFactory();
		if (commands != null) {
			beans.addBean("commands", commands);
		}
		return new AdminBotPoller(telegram, store, beans.getBeanProvider(AdminCommands.class), enabled,
				String.valueOf(CHAT), users, Duration.ofSeconds(50), Duration.ofMinutes(5), BACKOFF,
				Clock.fixed(NOW, ZoneOffset.UTC), duration -> { });
	}

	private AdminBotPoller ready() {
		AdminBotPoller poller = poller(true, ADMIN + ", 222", handled::add);
		assertTrue(poller.prepare());
		return poller;
	}

	private void deliver(JsonNode... updates) {
		when(telegram.getUpdates(any(), any())).thenReturn(new TelegramClient.Updates(List.of(updates)));
	}

	// --- who may give a command ---

	@Test
	void aTextFromAnAllowedUserInTheAdminChatIsHandedOverOnce() {
		AdminBotPoller poller = ready();
		deliver(update(10, CHAT, ADMIN, "/status", NOW));

		assertEquals(Duration.ZERO, poller.pollOnce());

		assertEquals(List.of(new AdminCommands.Message(10, CHAT, ADMIN, "/status", NOW)), handled);
		assertEquals(Map.of(10L, AdminBotUpdates.Outcome.ACCEPTED), store.taken);
	}

	@Test
	void withoutAListEveryMemberOfTheAdminChatMayGiveACommandButNoBotAndNoOtherChat() {
		AdminBotPoller poller = poller(true, "", handled::add);
		assertTrue(poller.prepare());
		JsonNode bot = update(23, CHAT, 444L, "/status", NOW);
		((tools.jackson.databind.node.ObjectNode) bot.path("message").path("from")).put("is_bot", true);
		deliver(update(20, CHAT, ADMIN, "/status", NOW), update(21, CHAT, 333L, "/help", NOW),
				update(22, 333L, 333L, "/status", NOW), // a private chat with the bot
				update(24, -100999L, 333L, "/status", NOW), bot);

		poller.pollOnce();

		assertEquals(List.of(new AdminCommands.Message(20, CHAT, ADMIN, "/status", NOW),
				new AdminCommands.Message(21, CHAT, 333L, "/help", NOW)), handled);
		assertEquals(Map.of(20L, AdminBotUpdates.Outcome.ACCEPTED, 21L, AdminBotUpdates.Outcome.ACCEPTED,
				22L, AdminBotUpdates.Outcome.IGNORED, 23L, AdminBotUpdates.Outcome.IGNORED,
				24L, AdminBotUpdates.Outcome.IGNORED), store.taken);
	}

	@Test
	void otherChatsUsersBotsAndNonTextUpdatesAreIgnoredWithoutAnAnswer() {
		AdminBotPoller poller = ready();
		JsonNode bot = update(15, CHAT, ADMIN, "/status", NOW);
		((tools.jackson.databind.node.ObjectNode) bot.path("message").path("from")).put("is_bot", true);
		deliver(update(11, -100999L, ADMIN, "/status", NOW), // another chat
				update(12, CHAT, 333L, "/recover 2026-12-20", NOW), // a user not allowed
				update(13, ADMIN, ADMIN, "/status", NOW), // the admin's private chat with the bot
				json("{\"update_id\":14,\"message\":{\"date\":%d,\"chat\":{\"id\":%d},\"from\":{\"id\":%d},\"photo\":[]}}"
						.formatted(NOW.getEpochSecond(), CHAT, ADMIN)), // no text
				bot,
				json("{\"update_id\":16,\"edited_message\":{\"text\":\"/status\"}}"));

		poller.pollOnce();

		assertTrue(handled.isEmpty());
		assertEquals(6, store.taken.size());
		assertTrue(store.taken.values().stream().allMatch(AdminBotUpdates.Outcome.IGNORED::equals));
		verify(telegram, never()).send(anyString(), anyString());
	}

	@Test
	void aCommandLeftWhilePollingWasOffIsNotRun() {
		AdminBotPoller poller = ready();
		deliver(update(20, CHAT, ADMIN, "/recover 2026-12-20", NOW.minus(Duration.ofMinutes(6))),
				update(21, CHAT, ADMIN, "/status", NOW.minus(Duration.ofMinutes(4))));

		poller.pollOnce();

		assertEquals(List.of(21L), handled.stream().map(AdminCommands.Message::updateId).toList());
		assertEquals(AdminBotUpdates.Outcome.STALE, store.taken.get(20L));
	}

	// --- at most once ---

	@Test
	void aRepeatedDeliveryIsNotRunAgainAndTheOffsetMovesPastEachUpdate() {
		AdminBotPoller poller = ready();
		deliver(update(31, CHAT, ADMIN, "/resend SEL-1", NOW), update(30, CHAT, ADMIN, "/status", NOW));
		poller.pollOnce();
		poller.pollOnce();

		assertEquals(List.of(30L, 31L), handled.stream().map(AdminCommands.Message::updateId).toList());
		ArgumentCaptor<OptionalLong> offsets = ArgumentCaptor.forClass(OptionalLong.class);
		verify(telegram, atLeastOnce()).getUpdates(offsets.capture(), any());
		assertEquals(List.of(OptionalLong.empty(), OptionalLong.of(32)), offsets.getAllValues());
	}

	@Test
	void afterARestartPollingResumesAfterTheLastTakenUpdateAndSkipsAnyTakenOneDeliveredAgain() {
		// Update 40 was recorded, then the process stopped before (or after) running it.
		store.take(40, AdminBotUpdates.Outcome.ACCEPTED, OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC));
		AdminBotPoller restarted = ready();
		deliver(update(40, CHAT, ADMIN, "/revoke RPT-1 유출", NOW), update(41, CHAT, ADMIN, "/status", NOW));

		restarted.pollOnce();

		assertEquals(List.of(41L), handled.stream().map(AdminCommands.Message::updateId).toList());
		verify(telegram).getUpdates(OptionalLong.of(41), Duration.ofSeconds(50));
	}

	@Test
	void anUpdateThatCouldNotBeRecordedIsNotRunAndIsAskedForAgain() {
		AdminBotPoller poller = ready();
		store.failOn = 51L;
		deliver(update(50, CHAT, ADMIN, "/status", NOW), update(51, CHAT, ADMIN, "/recover 2026-12-20", NOW));

		assertThrows(IllegalStateException.class, poller::pollOnce);
		store.failOn = null;
		poller.pollOnce();

		assertEquals(List.of(50L, 51L), handled.stream().map(AdminCommands.Message::updateId).toList());
		ArgumentCaptor<OptionalLong> offsets = ArgumentCaptor.forClass(OptionalLong.class);
		verify(telegram, atLeastOnce()).getUpdates(offsets.capture(), any());
		assertEquals(OptionalLong.of(51), offsets.getAllValues().get(1));
	}

	@Test
	void aFailedCommandIsNotRunAgainAndTheNextOneStillRuns() {
		List<Long> seen = new ArrayList<>();
		AdminBotPoller poller = poller(true, String.valueOf(ADMIN), message -> {
			seen.add(message.updateId());
			if (message.updateId() == 60) {
				throw new IllegalStateException("evaluation service down");
			}
		});
		assertTrue(poller.prepare());
		deliver(update(60, CHAT, ADMIN, "/status", NOW), update(61, CHAT, ADMIN, "/help", NOW));

		poller.pollOnce();
		poller.pollOnce();

		assertEquals(List.of(60L, 61L), seen);
	}

	// --- Telegram failures ---

	@Test
	void anotherPollerABadTokenAndOtherFailuresWaitBeforeTheNextPoll() {
		AdminBotPoller poller = ready();

		when(telegram.getUpdates(any(), any())).thenReturn(new TelegramClient.Conflict());
		assertEquals(Duration.ofSeconds(30), poller.pollOnce());
		when(telegram.getUpdates(any(), any())).thenReturn(new TelegramClient.Refused(401));
		assertEquals(Duration.ofMinutes(5), poller.pollOnce());
		when(telegram.getUpdates(any(), any())).thenReturn(new TelegramClient.RetryPoll(Duration.ZERO, "HTTP 502"));
		assertEquals(Duration.ofSeconds(5), poller.pollOnce());
		when(telegram.getUpdates(any(), any())).thenReturn(new TelegramClient.RetryPoll(Duration.ofSeconds(40), "HTTP 429"));
		assertEquals(Duration.ofSeconds(40), poller.pollOnce());

		assertTrue(handled.isEmpty());
		assertTrue(store.taken.isEmpty());
	}

	// --- off unless turned on and complete ---

	@Test
	void pollingIsOffByDefaultAndStaysOffWithAMissingOrBrokenSetting() {
		assertFalse(poller(false, String.valueOf(ADMIN), handled::add).prepare());
		assertFalse(poller(true, "111,abc", handled::add).prepare());
		assertFalse(poller(true, String.valueOf(ADMIN), null).prepare());
		when(telegram.configured()).thenReturn(false);
		assertFalse(poller(true, String.valueOf(ADMIN), handled::add).prepare());

		AdminBotPoller off = poller(false, String.valueOf(ADMIN), handled::add);
		off.start();
		assertFalse(off.isRunning());
		verify(telegram, never()).getUpdates(any(), any());
	}

	@Test
	void theDedicatedThreadPollsUntilStopped() throws InterruptedException {
		when(telegram.getUpdates(any(), any())).thenAnswer(call -> {
			Thread.sleep(10); // a long poll that finds nothing
			return new TelegramClient.Updates(List.of());
		});
		AdminBotPoller poller = poller(true, String.valueOf(ADMIN), handled::add);

		poller.start();
		assertTrue(poller.isRunning());
		Thread.sleep(100);
		poller.stop();

		assertFalse(poller.isRunning());
		verify(telegram, atLeastOnce()).getUpdates(any(), any());
		assertTrue(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> "admin-bot-poller".equals(t.getName())));
	}

	// --- helpers ---

	private static JsonNode update(long updateId, long chatId, long fromId, String text, Instant sentAt) {
		Map<String, Object> message = new LinkedHashMap<>();
		message.put("message_id", updateId * 10);
		message.put("from", Map.of("id", fromId, "is_bot", false));
		message.put("chat", Map.of("id", chatId, "type", "supergroup"));
		message.put("date", sentAt.getEpochSecond());
		message.put("text", text);
		return PublicationMessageTest.JSON.valueToTree(Map.of("update_id", updateId, "message", message));
	}

	private static JsonNode json(String text) {
		return PublicationMessageTest.JSON.readTree(text);
	}

	/** V3 {@code admin_update} in memory: one row per update, never replaced. */
	static final class MemoryUpdates extends AdminBotUpdates {

		final Map<Long, Outcome> taken = new LinkedHashMap<>();
		Long failOn;

		MemoryUpdates() {
			super(null);
		}

		@Override
		OptionalLong lastUpdateId() {
			return taken.keySet().stream().mapToLong(Long::longValue).max();
		}

		@Override
		boolean take(long updateId, Outcome outcome, OffsetDateTime at) {
			if (Long.valueOf(updateId).equals(failOn)) {
				throw new IllegalStateException("database unavailable");
			}
			return taken.putIfAbsent(updateId, outcome) == null;
		}
	}
}
