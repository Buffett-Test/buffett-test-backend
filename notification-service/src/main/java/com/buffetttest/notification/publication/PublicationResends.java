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
import com.buffetttest.notification.telegram.TelegramFailure;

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
		PostState state = store.latestResend(selectionId).map(PublicationStore.Resend::status).orElse(original.status());
		switch (state) {
			case POSTED -> throw RequestRejected.alreadyPosted();
			case UNKNOWN -> {
				if (!confirmedNotPosted) {
					throw RequestRejected.confirmationRequired();
				}
			}
			case FAILED -> { }
			case ACCEPTED, SENDING -> throw RequestRejected.inProgress();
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
				store.resendPosted(selectionId, resendNo, posted.messageId(), now());
				publications.announcePosted(selectionId, resendNo);
				yield new Result(selectionId, resendNo, PostState.POSTED.name(), null);
			}
			case TelegramClient.Rejected rejected -> end(selectionId, resendNo, TelegramFailure.REJECTED);
			// No automatic retry here: the admin can resend again.
			case TelegramClient.Retry retry -> end(selectionId, resendNo, TelegramFailure.UNAVAILABLE);
			case TelegramClient.Lost lost -> end(selectionId, resendNo, TelegramFailure.RESPONSE_LOST);
		};
		log.info("Publication {} resend {}: {}", selectionId, resendNo, answer.status());
		return answer;
	}

	private Result end(String selectionId, int resendNo, TelegramFailure failure) {
		store.resendEnded(selectionId, resendNo, failure, now());
		alerts.publicationEnded(selectionId, failure);
		return new Result(selectionId, resendNo, PostState.of(failure).name(), failure.code());
	}

	private OffsetDateTime now() {
		return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
	}
}
