package com.buffetttest.notification.publication;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import com.buffetttest.notification.RequestRejected;
import com.buffetttest.notification.alert.AdminAlerts;
import com.buffetttest.notification.telegram.TelegramClient;

/**
 * Channel posts (decision record §30): one per selectionId; a repeated request returns the existing state and never
 * posts again. The start of each Telegram call is recorded before the call. Telegram's answer decides the state:
 * <ul>
 * <li>{@code 200 ok} → {@code POSTED};</li>
 * <li>{@code 400·401·403} → {@code FAILED} ({@code TELEGRAM_REJECTED});</li>
 * <li>{@code 429} or a connection that never opened → up to 3 retries within about 5 minutes, then {@code FAILED}
 * ({@code TELEGRAM_UNAVAILABLE});</li>
 * <li>{@code 5xx}, a timeout or cut after sending, or a restart during the call → {@code UNKNOWN}, never retried.</li>
 * </ul>
 * {@code FAILED} and {@code UNKNOWN} are reported to the admin chat.
 */
@Service
class PublicationService {

	private static final Logger log = LoggerFactory.getLogger(PublicationService.class);
	private static final ZoneId KST = ZoneId.of("Asia/Seoul");
	static final int MAX_RETRIES = 3;
	static final Duration RETRY_WINDOW = Duration.ofMinutes(5);
	private static final Duration FIRST_RECONNECT = Duration.ofSeconds(30);
	private static final Map<String, String> ERROR_MESSAGES = Map.of(
			"TELEGRAM_REJECTED", "텔레그램이 게시 요청을 거절했습니다",
			"TELEGRAM_UNAVAILABLE", "텔레그램에 연결하지 못해 게시하지 못했습니다",
			"TELEGRAM_RESPONSE_LOST", "텔레그램 응답을 받지 못해 게시 여부를 알 수 없습니다. 관리자가 채널을 확인할 때까지 다시 게시하지 않습니다");

	/** Answer of {@code POST /v1/publications}. */
	record Accepted(String selectionId, String status) {}

	/**
	 * Answer of {@code GET /v1/publications/{selectionId}}. After an admin resend (backend #50) the status, post time
	 * and error are the latest resend's and {@code resends} counts them; without one it is left out.
	 */
	record Status(String selectionId, String status, String postedAt, int attempts, Error error,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
			int resends) {

		Status(String selectionId, String status, String postedAt, int attempts, Error error) {
			this(selectionId, status, postedAt, attempts, error, 0);
		}
	}

	record Error(String code, String message) {}

	private final PublicationStore store;
	private final TelegramClient telegram;
	private final AdminAlerts alerts;
	private final String chatId;
	private final Clock clock;
	/** Whether this process has settled the sends a previous process left started. */
	private boolean recovered;

	@Autowired
	PublicationService(PublicationStore store, TelegramClient telegram, AdminAlerts alerts,
			@Value("${telegram.channel-id:}") String chatId) {
		this(store, telegram, alerts, chatId, Clock.systemUTC());
	}

	PublicationService(PublicationStore store, TelegramClient telegram, AdminAlerts alerts, String chatId, Clock clock) {
		this.store = store;
		this.telegram = telegram;
		this.alerts = alerts;
		this.chatId = chatId == null ? "" : chatId.trim();
		this.clock = clock;
	}

	Accepted accept(Map<?, ?> body) {
		Publication publication = Publication.parse(body);
		String message = PublicationMessage.text(publication);
		if (!store.insertOrMatch(publication, body, message, now())) {
			throw RequestRejected.conflict();
		}
		Status status = status(publication.selectionId()).orElseThrow();
		return new Accepted(status.selectionId(), status.status());
	}

	Optional<Status> status(String selectionId) {
		return store.find(selectionId).map(row -> {
			var resend = store.latestResend(selectionId);
			String status = resend.map(PublicationStore.Resend::status).orElse(row.status());
			OffsetDateTime postedAt = resend.isPresent() ? resend.get().postedAt() : row.postedAt();
			String errorCode = resend.isPresent() ? resend.get().errorCode() : row.errorCode();
			return new Status(row.selectionId(), "SENDING".equals(status) ? "ACCEPTED" : status,
					postedAt == null ? null
							: postedAt.atZoneSameInstant(KST).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
					row.attempts(), errorCode == null ? null : new Error(errorCode, ERROR_MESSAGES.get(errorCode)),
					resend.map(PublicationStore.Resend::count).orElse(0));
		});
	}

	/**
	 * Sends every publication that is due, one Telegram call each. The first run settles the sends a previous process
	 * left behind before it claims anything, so no send this process starts can be taken for an interrupted one.
	 */
	@Scheduled(fixedDelayString = "${telegram.poll-delay:2000}")
	void deliverDue() {
		recoverInterrupted();
		if (!telegram.configured() || chatId.isEmpty()) {
			return;
		}
		Optional<PublicationStore.Row> claimed;
		while ((claimed = store.claimDue(now())).isPresent()) {
			deliver(claimed.get());
		}
	}

	private void deliver(PublicationStore.Row row) {
		TelegramClient.Result result;
		try {
			result = telegram.send(chatId, row.message());
		} catch (RuntimeException ex) {
			result = new TelegramClient.Lost(ex.getClass().getSimpleName());
		}
		OffsetDateTime now = now();
		switch (result) {
			case TelegramClient.Posted posted -> {
				store.posted(row.selectionId(), posted.messageId(), now);
				log.info("Publication {} posted (attempt {})", row.selectionId(), row.attempts());
				announcePosted(row.selectionId(), null);
			}
			case TelegramClient.Rejected rejected -> end(row.selectionId(), "FAILED", "TELEGRAM_REJECTED", now,
					"rejected with HTTP " + rejected.httpStatus());
			case TelegramClient.Lost lost -> end(row.selectionId(), "UNKNOWN", "TELEGRAM_RESPONSE_LOST", now, lost.reason());
			case TelegramClient.Retry retry -> {
				int retriesUsed = row.attempts() - 1;
				Duration wait = retry.after().isZero() ? FIRST_RECONNECT.multipliedBy(1L << retriesUsed) : retry.after();
				OffsetDateTime next = now.plus(wait);
				if (retriesUsed >= MAX_RETRIES || next.isAfter(row.firstAttemptAt().plus(RETRY_WINDOW))) {
					end(row.selectionId(), "FAILED", "TELEGRAM_UNAVAILABLE", now, "no post after " + row.attempts() + " attempts");
				} else {
					store.retryAt(row.selectionId(), next);
					log.warn("Publication {} not sent (attempt {}); retrying at {}", row.selectionId(), row.attempts(), next);
				}
			}
		}
	}

	/**
	 * A send whose start was recorded before a restart may have been posted: it becomes UNKNOWN and is not resent.
	 * Runs once per process, before its first claim; after that every recorded start belongs to this process. Not an
	 * {@code ApplicationReadyEvent} listener: scheduled runs begin before that event and could claim a send first.
	 */
	synchronized void recoverInterrupted() {
		if (recovered) {
			return;
		}
		for (String selectionId : store.markInterruptedUnknown(now())) {
			log.error("Publication {} was being sent when the service stopped; marked UNKNOWN", selectionId);
			alerts.publicationEnded(selectionId, "UNKNOWN", "TELEGRAM_RESPONSE_LOST");
		}
		for (String selectionId : store.markInterruptedResendsUnknown(now())) {
			log.error("A resend of {} was being sent when the service stopped; marked UNKNOWN", selectionId);
			alerts.publicationEnded(selectionId, "UNKNOWN", "TELEGRAM_RESPONSE_LOST");
		}
		recovered = true;
	}

	/**
	 * PUBLISHED to the admin chat, after the first post or an admin resend ({@code resendNo}) became POSTED. The post
	 * already stands, so a failure here is only logged.
	 */
	void announcePosted(String selectionId, Integer resendNo) {
		try {
			alerts.published(selectionId, store.summary(selectionId)
					.map(summary -> new AdminAlerts.Posted(summary.kind(), summary.candidates(), summary.asOf())).orElse(null),
					resendNo);
		} catch (RuntimeException ex) {
			log.error("PUBLISHED alert for {} was not sent ({})", selectionId, ex.getClass().getSimpleName());
		}
	}

	private void end(String selectionId, String status, String errorCode, OffsetDateTime now, String reason) {
		if ("UNKNOWN".equals(status)) {
			store.unknown(selectionId, now);
			log.error("Publication {} UNKNOWN ({}); not resent until an admin checks the channel", selectionId, reason);
		} else {
			store.failed(selectionId, errorCode, now);
			log.error("Publication {} FAILED {} ({})", selectionId, errorCode, reason);
		}
		alerts.publicationEnded(selectionId, status, errorCode);
	}

	private OffsetDateTime now() {
		return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
	}
}
