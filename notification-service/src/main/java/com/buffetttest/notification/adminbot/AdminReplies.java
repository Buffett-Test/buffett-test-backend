package com.buffetttest.notification.adminbot;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.buffetttest.notification.telegram.TelegramClient;

/** The admin bot's reply texts: what each answer of the admin API reads as in the admin chat (backend #50, #57). */
final class AdminReplies {

	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	static final int MAX_TEXT = 4096;

	static final String HELP = """
			[관리자 명령]
			/status [일요일] - 주간 평가·게시 상태. 날짜를 빼면 가장 최근 주
			/evaluate [일요일] - 아직 돌지 않은 주를 지금 선별·평가(실제 모델 비용). 날짜를 빼면 이번 주
			/recover [일요일] - 게시 결정 전, 실패·미접수 기업을 다시 평가하고 다시 선정
			/publish [일요일] - 선정이 끝난 주의 게시를 지금 결정하고 채널에 보냄. 날짜를 빼면 이번 주
			/resend <선정 ID> - 실패한 채널 게시를 다시 보냄
			/revoke <리포트 ID> <사유> - 리포트 링크를 영구히 막음
			/quote - 랜덤으로 고른 명언을 미리 보고 채널에 보냄
			/confirm <코드> - 위 여섯 명령을 실행(요청한 관리자만, 5분 안, 한 번)
			/help - 이 안내
			날짜는 2026-12-27처럼 씁니다.""";

	@SuppressWarnings("unchecked")
	static String statusText(LocalDate sunday, Map<String, Object> body) {
		List<String> lines = new ArrayList<>();
		lines.add("[주간 상태] " + body.get("batchId") + " (일요일 " + sunday + ")");
		lines.add("기준 시점 " + time(body.get("asOf")) + " · 가격일 " + body.get("priceDate"));
		lines.add("평가 시작 " + time(body.get("claimedAt")) + " · 게시 마감 " + time(body.get("publicationCutoff")));
		lines.add("실행 중: " + (Boolean.TRUE.equals(body.get("running")) ? "예" : "아니오"));
		if (body.get("small") instanceof Map<?, ?> small) {
			lines.add("Small: " + small.get("total") + "곳 중 완료 " + small.get("completed") + " · 실패 " + small.get("failed")
					+ " · 대기 " + small.get("pending") + " · 미접수 " + small.get("notSubmitted"));
			if (small.get("companies") instanceof List<?> companies) {
				for (Object item : companies) {
					Map<String, Object> company = (Map<String, Object>) item;
					if (!"COMPLETED".equals(company.get("status"))) {
						lines.add("- " + company.get("companyId") + " " + text(company.get("name")) + ": "
								+ company.get("status") + detail(company.get("errorCode"), company.get("reviewReason"))
								+ " · 시도 " + company.get("attempts"));
					}
				}
			}
		}
		List<?> selections = body.get("selections") instanceof List<?> list ? list : List.of();
		lines.add("선정 시도 " + selections.size() + "건");
		for (Object item : selections) {
			Map<String, Object> selection = (Map<String, Object>) item;
			lines.add("- " + selection.get("selectionId") + (Boolean.TRUE.equals(selection.get("current")) ? " (현재)" : "")
					+ ": " + selection.get("status") + " · " + text(selection.get("completion")) + " · "
					+ text(selection.get("batchResult")) + " · 게시 가능 "
					+ (Boolean.TRUE.equals(selection.get("publishable")) ? "예" : "아니오")
					+ (Boolean.FALSE.equals(selection.get("recordedByCutoff")) ? " · 마감 뒤 기록" : ""));
		}
		if (body.get("publication") instanceof Map<?, ?> publication) {
			lines.add("게시 결정: " + publication.get("decision")
					+ (publication.get("holdReason") != null ? " (" + publication.get("holdReason") + ")" : "") + " · "
					+ time(publication.get("decidedAt")) + (publication.get("selectionId") != null
							? " · " + publication.get("selectionId") : "")
					+ (Boolean.TRUE.equals(publication.get("deliveryFailed")) ? " · 알림 서비스 전달 실패" : ""));
		} else {
			lines.add("게시 결정: 아직 없음");
		}
		if (body.get("notification") instanceof Map<?, ?> post) {
			lines.add("채널 게시: " + post.get("status") + (post.get("postedAt") != null ? " " + time(post.get("postedAt")) : "")
					+ (post.get("errorCode") != null ? " (" + post.get("errorCode") + ")" : "") + " · 시도 "
					+ post.get("attempts") + " · 재게시 " + post.get("resends"));
		} else if (body.get("notificationError") != null) {
			lines.add("채널 게시: 알림 서비스에서 읽지 못함");
		}
		List<?> reports = body.get("reports") instanceof List<?> list ? list : List.of();
		lines.add("리포트 " + reports.size() + "건");
		for (Object item : reports) {
			Map<String, Object> report = (Map<String, Object>) item;
			lines.add("- " + report.get("reportId") + " (" + report.get("selectionId") + ") 발급 " + time(report.get("issuedAt"))
					+ (report.get("revokedAt") != null ? " · 폐기 " + time(report.get("revokedAt")) : ""));
		}
		return fit(String.join("\n", lines));
	}

	static String evaluated(String sunday, AdminApi.Answer answer) {
		if (answer instanceof AdminApi.Ok ok) {
			return "평가를 시작했습니다: " + ok.body().get("batchId") + " · 대상 " + ok.body().get("companies") + "곳 · 가격일 "
					+ ok.body().get("priceDate") + "\n끝나면 EVALUATION_FINISHED(실패하면 EVALUATION_FAILED)로 알립니다.";
		}
		return notDone(answer, "평가", "평가를 시작하지 못했습니다", "/status " + sunday + " 로");
	}

	static String published(String sunday, AdminApi.Answer answer) {
		if (answer instanceof AdminApi.Ok ok) {
			Map<String, Object> body = ok.body();
			String head = "게시를 결정했습니다: " + body.get("batchId") + " · " + body.get("decision")
					+ (body.get("selectionId") != null ? " · " + body.get("selectionId") : "")
					+ (body.get("holdReason") != null ? " (" + body.get("holdReason") + ")" : "");
			if ("HELD".equals(body.get("decision"))) {
				return head + "\n보류로 확정돼 채널에 올리지 않습니다.";
			}
			if (Boolean.TRUE.equals(body.get("deliveryFailed"))) {
				return head + "\n알림 서비스에 넘기지 못했습니다. /status로 확인하세요.";
			}
			return head + "\n알림 서비스가 채널에 게시합니다. 끝나면 PUBLISHED(실패하면 TELEGRAM_FAILED·TELEGRAM_UNKNOWN)로 알립니다.";
		}
		return notDone(answer, "게시", "게시를 결정하지 못했습니다", "/status " + sunday + " 로");
	}

	static String recovered(String sunday, AdminApi.Answer answer) {
		if (answer instanceof AdminApi.Ok ok) {
			return "재평가를 시작했습니다: " + ok.body().get("batchId") + "\n다시 평가: " + list(ok.body().get("retrying"))
					+ "\n결과 대기: " + list(ok.body().get("waiting")) + "\n끝나면 관리자 알림으로 결과를 알립니다.";
		}
		return notDone(answer, "재평가", "재평가를 시작하지 못했습니다", "/status " + sunday + " 로");
	}

	static String resent(String selectionId, AdminApi.Answer answer) {
		if (answer instanceof AdminApi.Ok ok) {
			Object status = ok.body().get("status");
			return switch (String.valueOf(status)) {
				case "POSTED" -> selectionId + " 재게시 " + ok.body().get("resend") + "회차: 채널에 게시했습니다.";
				case "FAILED" -> selectionId + " 재게시 " + ok.body().get("resend") + "회차: 실패했습니다("
						+ ok.body().get("errorCode") + "). 채널에 올라가지 않았습니다.";
				default -> selectionId + " 재게시 " + ok.body().get("resend") + "회차: 게시 여부를 알 수 없습니다("
						+ ok.body().get("errorCode") + "). 채널을 확인하기 전에는 다시 보내지 마세요.";
			};
		}
		return notDone(answer, "재게시", "재게시하지 못했습니다", "채널을");
	}

	static String quoted(TelegramClient.Result result) {
		return switch (result) {
			case TelegramClient.Posted posted -> "명언을 채널에 올렸습니다.";
			case TelegramClient.Lost lost -> "게시 여부를 알 수 없습니다. 채널을 확인하기 전에는 다시 보내지 마세요.";
			case TelegramClient.Rejected rejected -> "텔레그램이 거절해(HTTP " + rejected.httpStatus() + ") 채널에 올라가지 않았습니다.";
			case TelegramClient.Retry retry -> "텔레그램이 잠시 뒤 다시 보내라고 해 채널에 올라가지 않았습니다.";
		};
	}

	static String revoked(AdminApi.Answer answer) {
		if (answer instanceof AdminApi.Ok ok) {
			return "리포트를 폐기했습니다: " + ok.body().get("reportId") + " (" + ok.body().get("selectionId") + ") "
					+ time(ok.body().get("revokedAt"));
		}
		return notDone(answer, "폐기", "리포트를 폐기하지 못했습니다", "/status로");
	}

	/**
	 * A command's answer that is not a success. An unanswered command may have run, so it is not called a failure:
	 * the admin checks first ({@code check} is what to check, with its particle).
	 */
	static String notDone(AdminApi.Answer answer, String request, String what, String check) {
		if (answer instanceof AdminApi.NoAnswer) {
			return request + " 요청을 보냈지만 응답을 받지 못했습니다. 이미 실행됐을 수 있습니다. " + check
					+ " 확인하기 전에는 다시 요청하지 마세요.";
		}
		return failure(answer, what);
	}

	/** An API answer that is not a success, in words; an unanswered call is not retried. */
	static String failure(AdminApi.Answer answer, String what) {
		return switch (answer) {
			case AdminApi.Failed failed -> what + ": " + reason(failed);
			case AdminApi.NotSent notSent -> what + ": 서비스에 연결하지 못했습니다. 실행되지 않았습니다.";
			case AdminApi.NoAnswer noAnswer -> what + ": 응답을 받지 못해 결과를 알 수 없습니다. /status로 확인하기 전에는 다시 요청하지 마세요.";
			case AdminApi.Ok ok -> what;
		};
	}

	static String reason(AdminApi.Failed failed) {
		String error = failed.error();
		if (error == null) {
			return "HTTP " + failed.status();
		}
		return switch (error) {
			case "BATCH_NOT_FOUND" -> "그 주의 배치가 없습니다.";
			case "ALREADY_DECIDED" -> "이미 게시가 결정된 주라 재평가하지 않습니다.";
			case "RECOVERY_RUNNING" -> "이 주의 재평가가 이미 진행 중입니다.";
			case "EVALUATION_RUNNING" -> "이 주의 평가나 재평가가 아직 진행 중입니다.";
			case "NOTHING_TO_RECOVER" -> "다시 평가할 기업이 없습니다.";
			case "ALREADY_CLAIMED" -> "이미 평가를 실행한 주입니다.";
			case "NO_TARGETS" -> "선별된 평가 대상이 없습니다(선별 실패 또는 적격 기업 없음).";
			case "INVALID_SUNDAY" -> "일요일 날짜가 아닙니다.";
			case "REASON_REQUIRED" -> "사유가 필요합니다.";
			case "REPORT_NOT_FOUND" -> "리포트가 없거나 이미 폐기됐습니다.";
			case "PUBLICATION_NOT_FOUND" -> "그 선정 ID의 게시가 없습니다.";
			case "ALREADY_POSTED" -> "이미 채널에 게시됐습니다.";
			case "CONFIRMATION_REQUIRED" -> "게시 여부를 알 수 없는 글이라 채널 확인이 필요합니다. /resend로 다시 요청하세요.";
			case "PUBLICATION_IN_PROGRESS" -> "아직 게시 중입니다.";
			case "TELEGRAM_NOT_CONFIGURED" -> "봇 토큰이나 채널이 설정되지 않았습니다.";
			default -> error + " (HTTP " + failed.status() + ")";
		};
	}

	static String usage(String form) {
		return "사용법: " + form;
	}

	static String time(Object iso) {
		if (iso == null) {
			return "-";
		}
		try {
			return OffsetDateTime.parse(iso.toString()).atZoneSameInstant(KST)
					.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
		} catch (DateTimeParseException ex) {
			return iso.toString();
		}
	}

	static String text(Object value) {
		return value == null ? "-" : value.toString();
	}

	static String detail(Object errorCode, Object reviewReason) {
		Object detail = errorCode != null ? errorCode : reviewReason;
		return detail == null ? "" : " (" + detail + ")";
	}

	static String list(Object items) {
		return items instanceof List<?> list && !list.isEmpty() ? String.join(", ", list.stream().map(String::valueOf).toList())
				: "없음";
	}

	/** Cuts a reply to one Telegram message, at a line end where it can. */
	static String fit(String text) {
		if (text.length() <= MAX_TEXT) {
			return text;
		}
		String marker = "\n… (길어서 생략)";
		String cut = text.substring(0, MAX_TEXT - marker.length());
		int line = cut.lastIndexOf('\n');
		return (line > 0 ? cut.substring(0, line) : cut) + marker;
	}

	private AdminReplies() {}
}
