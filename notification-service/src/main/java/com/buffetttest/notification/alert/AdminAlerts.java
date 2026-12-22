package com.buffetttest.notification.alert;

import java.time.Clock;
import java.time.LocalDate;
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
import com.buffetttest.notification.Notice;
import com.buffetttest.notification.RequestRejected;
import com.buffetttest.notification.telegram.TelegramClient;

/**
 * Admin alerts to the separate admin chat (decision record §30 "관리자 알림", widened by §49): the batch, the
 * selection, the reason and the time, with the fixed notice and never a report link. Each alert is sent once and its
 * result only logged. Where the admin can act, the alert ends with the command to use ({@code /resend},
 * {@code /recover}).
 */
@Component
public class AdminAlerts {

	private static final Logger log = LoggerFactory.getLogger(AdminAlerts.class);
	private static final ZoneId KST = ZoneId.of("Asia/Seoul");
	private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
	/** Alerts the evaluation service asks for; the Telegram ones and PUBLISHED are raised here. */
	private static final Set<String> REQUESTED_KINDS = Set.of("PUBLICATION_HELD", "PUBLISHED_PARTIAL",
			"DELIVERY_FAILED", "EVALUATION_FAILED", "EVALUATION_FINISHED", "RECOVERY_FINISHED");
	private static final Set<String> HOLD_REASONS = Set.of("NO_RESULT_BY_CUTOFF", "NOT_PUBLISHABLE", "NOT_VERIFIED");
	private static final Set<String> FAILED_STAGES = Set.of("SMALL", "LARGE");

	public record Alert(String kind, String batchId, String selectionId, String reason, String detail, OffsetDateTime occurredAt,
			String hint) {

		Alert(String kind, String batchId, String selectionId, String reason, String detail, OffsetDateTime occurredAt) {
			this(kind, batchId, selectionId, reason, detail, occurredAt, null);
		}

		/** Body of {@code POST /v1/admin-alerts} (architecture example {@code notification-admin-alert.json}). */
		public static Alert parse(Map<?, ?> body) {
			return parse(body, Clock.systemUTC());
		}

		/**
		 * As above. {@code RECOVERY_FINISHED} comes from the admin recovery (backend #50) as it is sent there: without
		 * {@code occurredAt} (the time it arrives is used) and with its own fields, from which the detail is written.
		 */
		public static Alert parse(Map<?, ?> body, Clock clock) {
			if (body == null || !(body.get("kind") instanceof String kind) || !REQUESTED_KINDS.contains(kind)
					|| !(body.get("batchId") instanceof String batchId) || batchId.isBlank()
					|| !optionalText(body.get("selectionId")) || !optionalText(body.get("detail"))) {
				throw RequestRejected.invalidAlert("kind and batchId are required");
			}
			Object reason = body.get("reason");
			boolean reasonOk = switch (kind) {
				// Set.of(...).contains(null) throws, so a missing reason is checked first.
				case "PUBLICATION_HELD" -> reason != null && HOLD_REASONS.contains(reason);
				case "EVALUATION_FAILED" -> reason != null && FAILED_STAGES.contains(reason);
				case "RECOVERY_FINISHED" -> reason == null || "ALREADY_DECIDED".equals(reason);
				default -> reason == null;
			};
			if (!reasonOk) {
				throw RequestRejected.invalidAlert("reason");
			}
			OffsetDateTime occurredAt = time(body.get("occurredAt"),
					"RECOVERY_FINISHED".equals(kind) || "EVALUATION_FINISHED".equals(kind), clock);
			String selectionId = (String) body.get("selectionId");
			String detail = (String) body.get("detail");
			String hint = null;
			if ("EVALUATION_FAILED".equals(kind)) {
				hint = recoverHint(body, clock);
			} else if ("EVALUATION_FINISHED".equals(kind)) {
				detail = finishedDetail(body);
				hint = finishedHint(body);
			} else if ("RECOVERY_FINISHED".equals(kind)) {
				detail = recoveryDetail(body, reason);
			}
			return new Alert(kind, batchId, selectionId, (String) reason, detail, occurredAt, hint);
		}

		private static OffsetDateTime time(Object value, boolean optional, Clock clock) {
			if (value == null && optional) {
				return OffsetDateTime.now(clock);
			}
			if (!(value instanceof String text)) {
				throw RequestRejected.invalidAlert("occurredAt is required");
			}
			try {
				return OffsetDateTime.parse(text);
			} catch (DateTimeParseException ex) {
				throw RequestRejected.invalidAlert("occurredAt");
			}
		}

		/** {@code /recover <sunday>}, with the publication decision it must come before. */
		private static String recoverHint(Map<?, ?> body, Clock clock) {
			LocalDate sunday;
			try {
				sunday = LocalDate.parse(String.valueOf(body.get("sunday")));
			} catch (DateTimeParseException ex) {
				throw RequestRejected.invalidAlert("sunday");
			}
			String until = "";
			if (body.get("decisionAt") instanceof String decisionAt) {
				OffsetDateTime at;
				try {
					at = OffsetDateTime.parse(decisionAt);
				} catch (DateTimeParseException ex) {
					throw RequestRejected.invalidAlert("decisionAt");
				}
				if (!OffsetDateTime.now(clock).isBefore(at)) {
					return "게시 결정 시각이 지나 이 주는 /recover 로 바꿀 수 없습니다. /status " + sunday + " 로 상태를 확인하세요";
				}
				until = "(게시 결정 " + at.atZoneSameInstant(KST).format(MINUTE) + " 전까지)";
			}
			return "/recover " + sunday + " 로 실패·미평가 기업을 다시 평가하고 다시 선정할 수 있습니다" + until;
		}

		/** "평가를 마쳤습니다: 30곳 중 30곳, 선정 SELECTED, 게시 가능" (backend #57). */
		private static String finishedDetail(Map<?, ?> body) {
			if (!(body.get("evaluated") instanceof Number evaluated) || !(body.get("total") instanceof Number total)
					|| !(body.get("publishable") instanceof Boolean publishable)) {
				throw RequestRejected.invalidAlert("evaluated, total and publishable are required");
			}
			Object batchResult = body.get("batchResult");
			return "평가를 마쳤습니다: " + total + "곳 중 " + evaluated + "곳"
					+ (batchResult instanceof String result ? ", 선정 " + result : "")
					+ (publishable ? ", 게시 가능" : ", 게시 불가(검산을 통과하지 못함)");
		}

		/**
		 * What comes next: a manual run is published with {@code /publish}, a scheduled one is decided by itself at the
		 * cutoff. A result that cannot be published would be held (HELD) for good, so {@code /recover} is named first.
		 */
		private static String finishedHint(Map<?, ?> body) {
			LocalDate sunday;
			OffsetDateTime decisionAt;
			try {
				sunday = LocalDate.parse(String.valueOf(body.get("sunday")));
				decisionAt = OffsetDateTime.parse(String.valueOf(body.get("decisionAt")));
			} catch (DateTimeParseException ex) {
				throw RequestRejected.invalidAlert("sunday and decisionAt are required");
			}
			if (!(body.get("manual") instanceof Boolean manual)) {
				throw RequestRejected.invalidAlert("manual");
			}
			boolean publishable = Boolean.TRUE.equals(body.get("publishable"));
			String at = decisionAt.atZoneSameInstant(KST).format(MINUTE);
			if (manual) {
				return publishable ? "/publish " + sunday + " 로 게시하세요"
						: "/publish " + sunday + " 로 게시하면 보류(HELD)로 확정됩니다. /recover " + sunday + " 로 다시 돌릴 수 있습니다";
			}
			return publishable ? at + "에 자동 게시합니다"
					: at + " 자동 결정 때 보류(HELD)로 확정됩니다. 그 전에 /recover " + sunday + " 로 다시 돌릴 수 있습니다";
		}

		/** The recovery outcome in words; the evaluated count goes to the admin chat only (decision record §47). */
		private static String recoveryDetail(Map<?, ?> body, Object reason) {
			if (!(body.get("selectionStatus") instanceof String status) || status.isBlank()) {
				throw RequestRejected.invalidAlert("selectionStatus");
			}
			String counts = body.get("evaluated") instanceof Number evaluated && body.get("total") instanceof Number total
					? total + "곳 중 " + evaluated + "곳 평가" : null;
			String outcome = "ALREADY_DECIDED".equals(reason) ? "재평가 중 게시가 결정돼 다시 선정하지 않았습니다"
					: switch (status) {
						case "NOT_STARTED" -> "다시 선정하지 못했습니다(평가를 마친 기업이 없거나 선정 요청이 접수되지 않음)";
						case "NOT_RECORDED" -> "재선정 결과가 기록 기한 안에 오지 않았습니다";
						case "COMPLETED" -> "재선정을 마쳤습니다. 게시 가능: "
								+ (Boolean.TRUE.equals(body.get("publishable")) ? "예" : "아니오");
						default -> "재선정이 " + status + "(으)로 끝났습니다";
					};
			return counts == null ? outcome : outcome + ". " + counts;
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

	public AdminAlerts(TelegramClient telegram, String chatId, Clock clock) {
		this.telegram = telegram;
		this.chatId = chatId == null ? "" : chatId.trim();
		this.clock = clock;
	}

	/** Raised by this service when a channel post ends FAILED or UNKNOWN. */
	public void publicationEnded(String selectionId, String status, String errorCode) {
		boolean unknown = "UNKNOWN".equals(status);
		String kind = unknown ? "TELEGRAM_UNKNOWN" : "TELEGRAM_FAILED";
		String detail = switch (errorCode) {
			case "TELEGRAM_RESPONSE_LOST" -> "텔레그램 응답을 받지 못해 게시 여부를 알 수 없습니다. 채널을 확인할 때까지 다시 게시하지 않습니다";
			case "TELEGRAM_UNAVAILABLE" -> "텔레그램에 연결하지 못해 재시도 끝에 게시하지 못했습니다. 채널에는 올라가지 않았습니다";
			default -> "텔레그램이 게시를 거절했습니다. 봇 토큰과 채널 권한을 확인하세요";
		};
		String hint = unknown ? "채널에 이 글이 없음을 확인한 뒤에만 /resend " + selectionId + " 로 다시 보내세요"
				: "원인을 확인한 뒤 /resend " + selectionId + " 로 다시 보낼 수 있습니다";
		send(new Alert(kind, null, selectionId, errorCode, detail, OffsetDateTime.now(clock), hint));
	}

	/**
	 * Raised once a channel post is POSTED, by the first post or by an admin resend ({@code resendNo}, else null). A
	 * selection is POSTED at most once, so this is sent at most once per selection. Whether the batch was PARTIAL is
	 * told by the evaluation service's own PUBLISHED_PARTIAL.
	 */
	/** What was posted, as far as the alert tells it. */
	public record Posted(String kind, int candidates, OffsetDateTime asOf) {}

	public void published(String selectionId, Posted summary, Integer resendNo) {
		String what = summary == null ? "채널에 게시했습니다"
				: ("NO_CANDIDATES".equals(summary.kind()) ? "신규 관찰 후보 없음 공지를 채널에 게시했습니다"
						: "후보 " + summary.candidates() + "곳을 채널에 게시했습니다")
						+ (summary.asOf() == null ? "" : " (" + summary.asOf().atZoneSameInstant(KST).toLocalDate() + " 기준)");
		String detail = resendNo == null ? what : what + ". 관리자 재게시 " + resendNo + "회차";
		send(new Alert("PUBLISHED", null, selectionId, null, detail, OffsetDateTime.now(clock)));
	}

	public void send(Alert alert) {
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

	public static String text(Alert alert) {
		StringBuilder text = new StringBuilder("[관리자 알림] ").append(alert.kind()).append('\n');
		line(text, "배치", alert.batchId());
		line(text, "선정 ID", alert.selectionId());
		line(text, "사유", alert.reason());
		line(text, "설명", alert.detail());
		line(text, "시각", alert.occurredAt().atZoneSameInstant(KST).toOffsetDateTime()
				.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
		line(text, "안내", alert.hint());
		return text.append('\n').append(Notice.TEXT).toString();
	}

	private static void line(StringBuilder text, String label, String value) {
		if (value != null && !value.isBlank()) {
			text.append(label).append(": ").append(value).append('\n');
		}
	}
}
