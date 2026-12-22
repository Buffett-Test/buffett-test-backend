package com.buffetttest.notification.publication;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import com.buffetttest.notification.RequestRejected;
import com.buffetttest.notification.alert.AdminAlerts;
import com.buffetttest.notification.telegram.TelegramClient;

/**
 * Admin resend of a channel post (backend #50). The latest state decides: FAILED is sent again, UNKNOWN only when the
 * admin confirmed it is not on the channel, POSTED never, and a post still in progress is left alone. The original
 * record is not touched; each resend is recorded (SENDING) before its one Telegram call and judged once after it, as
 * the first post is but without automatic retries. FAILED and UNKNOWN are reported to the admin chat.
 */
@Service
class PublicationResends {

	private static final Logger log = LoggerFactory.getLogger(PublicationResends.class);

	/** Answer of {@code POST /admin/publications/{selectionId}/resend}. */
	record Result(String selectionId, int resend, String status, String errorCode) {}

	private final PublicationStore store;
	private final TelegramClient telegram;
	private final AdminAlerts alerts;
	private final PublicationService publications;
	private final String chatId;
	private final Clock clock;

	@Autowired
	PublicationResends(PublicationStore store, TelegramClient telegram, AdminAlerts alerts,
			PublicationService publications, @Value("${telegram.channel-id:}") String chatId) {
		this(store, telegram, alerts, publications, chatId, Clock.systemUTC());
	}

	PublicationResends(PublicationStore store, TelegramClient telegram, AdminAlerts alerts,
			PublicationService publications, String chatId, Clock clock) {
		this.store = store;
		this.telegram = telegram;
		this.alerts = alerts;
		this.publications = publications;
		this.chatId = chatId == null ? "" : chatId.trim();
		this.clock = clock;
	}

	Result resend(String selectionId, boolean confirmedNotPosted) {
		// A SENDING resend left by a previous process must be settled first, or it would block this one for good.
		publications.recoverInterrupted();
		var original = store.find(selectionId).orElseThrow(RequestRejected::notFound);
		String status = store.latestResend(selectionId).map(PublicationStore.Resend::status).orElse(original.status());
		switch (status) {
			case "POSTED" -> throw RequestRejected.alreadyPosted();
			case "UNKNOWN" -> {
				if (!confirmedNotPosted) {
					throw RequestRejected.confirmationRequired();
				}
			}
			case "FAILED" -> { }
			default -> throw RequestRejected.inProgress();
		}
		if (!telegram.configured() || chatId.isEmpty()) {
			throw RequestRejected.telegramNotConfigured();
		}
		int resendNo = store.beginResend(selectionId, confirmedNotPosted, now())
				.orElseThrow(RequestRejected::inProgress);
		TelegramClient.Result result;
		try {
			result = telegram.send(chatId, original.message());
		} catch (RuntimeException ex) {
			result = new TelegramClient.Lost(ex.getClass().getSimpleName());
		}
		Result answer = switch (result) {
			case TelegramClient.Posted posted -> {
				store.finishResend(selectionId, resendNo, "POSTED", posted.messageId(), null, now());
				publications.announcePosted(selectionId, resendNo);
				yield new Result(selectionId, resendNo, "POSTED", null);
			}
			case TelegramClient.Rejected rejected -> end(selectionId, resendNo, "FAILED", "TELEGRAM_REJECTED");
			// No automatic retry here: the admin can resend again.
			case TelegramClient.Retry retry -> end(selectionId, resendNo, "FAILED", "TELEGRAM_UNAVAILABLE");
			case TelegramClient.Lost lost -> end(selectionId, resendNo, "UNKNOWN", "TELEGRAM_RESPONSE_LOST");
		};
		log.info("Publication {} resend {}: {}", selectionId, resendNo, answer.status());
		return answer;
	}

	private Result end(String selectionId, int resendNo, String status, String errorCode) {
		store.finishResend(selectionId, resendNo, status, null, errorCode, now());
		alerts.publicationEnded(selectionId, status, errorCode);
		return new Result(selectionId, resendNo, status, errorCode);
	}

	private OffsetDateTime now() {
		return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
	}
}
