package com.buffetttest.notification;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Admin alerts to the separate admin chat (decision record §30 "관리자 알림"): the batch, the selection, the reason and
 * the time, with the fixed notice and never a report link. Each alert is sent once and its result only logged.
 */
@Component
class AdminAlerts {

	private static final Logger log = LoggerFactory.getLogger(AdminAlerts.class);
	private static final ZoneId KST = ZoneId.of("Asia/Seoul");
	/** Alerts the evaluation service asks for; the Telegram ones are raised here. */
	private static final Set<String> REQUESTED_KINDS = Set.of("PUBLICATION_HELD", "PUBLISHED_PARTIAL",
			"DELIVERY_FAILED");
	private static final Set<String> HOLD_REASONS = Set.of("NO_RESULT_BY_CUTOFF", "NOT_PUBLISHABLE", "NOT_VERIFIED");

	record Alert(String kind, String batchId, String selectionId, String reason, String detail, OffsetDateTime occurredAt) {

		/** Body of {@code POST /v1/admin-alerts} (architecture example {@code notification-admin-alert.json}). */
		static Alert parse(Map<?, ?> body) {
			if (body == null || !(body.get("kind") instanceof String kind) || !REQUESTED_KINDS.contains(kind)
					|| !(body.get("batchId") instanceof String batchId) || batchId.isBlank()
					|| !optionalText(body.get("selectionId")) || !optionalText(body.get("detail"))
					|| !(body.get("occurredAt") instanceof String occurredAt)) {
				throw PublicationRejected.invalidAlert("kind, batchId and occurredAt are required");
			}
			Object reason = body.get("reason");
			if ("PUBLICATION_HELD".equals(kind) ? !HOLD_REASONS.contains(reason) : reason != null) {
				throw PublicationRejected.invalidAlert("reason");
			}
			try {
				return new Alert(kind, batchId, (String) body.get("selectionId"), (String) reason,
						(String) body.get("detail"), OffsetDateTime.parse(occurredAt));
			} catch (DateTimeParseException ex) {
				throw PublicationRejected.invalidAlert("occurredAt");
			}
		}

		private static boolean optionalText(Object value) {
			return value == null || value instanceof String;
		}
	}

	private final TelegramClient telegram;
	private final String chatId;
	private final Clock clock;

	@Autowired
	AdminAlerts(TelegramClient telegram, @Value("${telegram.admin-chat-id:}") String chatId) {
		this(telegram, chatId, Clock.systemUTC());
	}

	AdminAlerts(TelegramClient telegram, String chatId, Clock clock) {
		this.telegram = telegram;
		this.chatId = chatId == null ? "" : chatId.trim();
		this.clock = clock;
	}

	/** Raised by this service when a channel post ends FAILED or UNKNOWN. */
	void publicationEnded(String selectionId, String status, String errorCode) {
		String kind = "UNKNOWN".equals(status) ? "TELEGRAM_UNKNOWN" : "TELEGRAM_FAILED";
		String detail = switch (errorCode) {
			case "TELEGRAM_RESPONSE_LOST" -> "텔레그램 응답을 받지 못해 게시 여부를 알 수 없습니다. 채널을 확인할 때까지 다시 게시하지 않습니다";
			case "TELEGRAM_UNAVAILABLE" -> "텔레그램에 연결하지 못해 재시도 끝에 게시하지 못했습니다. 채널에는 올라가지 않았습니다";
			default -> "텔레그램이 게시를 거절했습니다. 봇 토큰과 채널 권한을 확인하세요";
		};
		send(new Alert(kind, null, selectionId, errorCode, detail, OffsetDateTime.now(clock)));
	}

	void send(Alert alert) {
		if (chatId.isEmpty() || !telegram.configured()) {
			log.warn("Admin alert {} for {} was not sent: the admin chat is not configured", alert.kind(),
					alert.selectionId());
			return;
		}
		TelegramClient.Result result;
		try {
			result = telegram.send(chatId, text(alert));
		} catch (RuntimeException ex) {
			result = new TelegramClient.Lost(ex.getClass().getSimpleName());
		}
		if (result instanceof TelegramClient.Posted) {
			log.info("Admin alert {} for {} sent", alert.kind(), alert.selectionId());
		} else {
			log.error("Admin alert {} for {} was not confirmed: {}", alert.kind(), alert.selectionId(), result);
		}
	}

	static String text(Alert alert) {
		StringBuilder text = new StringBuilder("[관리자 알림] ").append(alert.kind()).append('\n');
		line(text, "배치", alert.batchId());
		line(text, "선정 ID", alert.selectionId());
		line(text, "사유", alert.reason());
		line(text, "설명", alert.detail());
		line(text, "시각", alert.occurredAt().atZoneSameInstant(KST).toOffsetDateTime()
				.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
		return text.append('\n').append(PublicationMessage.NOTICE).toString();
	}

	private static void line(StringBuilder text, String label, String value) {
		if (value != null && !value.isBlank()) {
			text.append(label).append(": ").append(value).append('\n');
		}
	}
}
