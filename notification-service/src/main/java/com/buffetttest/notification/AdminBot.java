package com.buffetttest.notification;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The admin chat's commands (backend #50, #57): {@code /status}, {@code /evaluate}, {@code /recover},
 * {@code /publish}, {@code /resend}, {@code /revoke}, {@code /confirm} and {@code /help}. Each answer is one plain-text message of at most 4096 characters, with IDs but
 * never a report link or token. The irreversible commands only show what would happen and a one-time code;
 * {@code /confirm <code>} from the same admin within the time limit runs the command, once. An admin API that does
 * not answer is not called again: the admin checks with {@code /status}.
 */
@Component
class AdminBot implements AdminCommands {

	private static final Logger log = LoggerFactory.getLogger(AdminBot.class);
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
			/confirm <코드> - 위 다섯 명령을 실행(요청한 관리자만, 5분 안, 한 번)
			/help - 이 안내
			날짜는 2026-12-27처럼 씁니다.""";

	private final AdminApi api;
	private final AdminConfirmations confirmations;
	private final TelegramClient telegram;
	private final Duration confirmTtl;
	private final Clock clock;

	@Autowired
	AdminBot(AdminApi api, AdminConfirmations confirmations, TelegramClient telegram,
			@Value("${telegram.admin-bot.confirm-ttl:PT5M}") Duration confirmTtl) {
		this(api, confirmations, telegram, confirmTtl, Clock.systemUTC());
	}

	AdminBot(AdminApi api, AdminConfirmations confirmations, TelegramClient telegram, Duration confirmTtl, Clock clock) {
		this.api = api;
		this.confirmations = confirmations;
		this.telegram = telegram;
		this.confirmTtl = confirmTtl;
		this.clock = clock;
	}

	@Override
	public void handle(Message message) {
		String reply;
		try {
			reply = answer(message);
		} catch (RuntimeException ex) {
			log.error("Admin command of update {} failed ({})", message.updateId(), ex.getClass().getSimpleName());
			reply = "명령을 처리하지 못했습니다. /status로 상태를 확인하세요.";
		}
		if (reply == null) {
			return;
		}
		TelegramClient.Result sent = telegram.send(String.valueOf(message.chatId()), fit(reply));
		if (!(sent instanceof TelegramClient.Posted)) {
			log.warn("Reply to admin update {} was not confirmed: {}", message.updateId(), sent);
		}
	}

	/** The reply to one message; null for a message that is not a command. */
	String answer(Message message) {
		String text = message.text().strip();
		if (!text.startsWith("/")) {
			return null;
		}
		String[] parts = text.split("\\s+", 3);
		String command = parts[0].toLowerCase(Locale.ROOT);
		int mention = command.indexOf('@');
		if (mention >= 0) {
			command = command.substring(0, mention);
		}
		String first = parts.length > 1 ? parts[1] : null;
		String rest = parts.length > 2 ? parts[2].strip() : null;
		return switch (command) {
			case "/status" -> parts.length > 2 ? usage("/status [일요일]") : status(first);
			case "/recover" -> parts.length > 2 ? usage("/recover [일요일]") : recover(first, message.fromId());
			case "/evaluate" -> parts.length > 2 ? usage("/evaluate [일요일]") : evaluate(first, message.fromId());
			case "/publish" -> parts.length > 2 ? usage("/publish [일요일]") : publish(first, message.fromId());
			case "/resend" -> first == null || rest != null ? usage("/resend <선정 ID>") : resend(first, message.fromId());
			case "/revoke" -> first == null || rest == null ? usage("/revoke <리포트 ID> <사유>")
					: revoke(first, rest, message.fromId());
			case "/confirm" -> first == null || rest != null ? usage("/confirm <코드>") : confirm(first, message.fromId());
			case "/help", "/start" -> HELP;
			default -> "알 수 없는 명령입니다. /help로 명령을 확인하세요.";
		};
	}

	// --- /status ---

	private String status(String date) {
		Week week = week(date);
		if (week.error() != null) {
			return week.error();
		}
		return switch (week.answer()) {
			case AdminApi.Ok ok -> statusText(week.sunday(), ok.body());
			case AdminApi.Answer other -> failure(other, "상태를 읽지 못했습니다");
		};
	}

	/** The Sunday asked for, or the most recent one with a batch (today's or the last; one week before if none). */
	private Week week(String date) {
		if (date != null) {
			LocalDate sunday = sunday(date);
			return sunday == null ? new Week(null, null, "날짜는 2026-12-27처럼 일요일로 씁니다.")
					: new Week(sunday, api.status(sunday), null);
		}
		LocalDate latest = LocalDate.ofInstant(clock.instant(), KST).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
		AdminApi.Answer answer = api.status(latest);
		if (answer instanceof AdminApi.Failed failed && "BATCH_NOT_FOUND".equals(failed.error())) {
			latest = latest.minusWeeks(1);
			answer = api.status(latest);
		}
		return new Week(latest, answer, null);
	}

	private record Week(LocalDate sunday, AdminApi.Answer answer, String error) {}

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

	// --- /recover ---

	@SuppressWarnings("unchecked")
	private String recover(String date, long fromId) {
		Week week = week(date);
		if (week.error() != null) {
			return week.error();
		}
		if (!(week.answer() instanceof AdminApi.Ok ok)) {
			return failure(week.answer(), "상태를 읽지 못해 재평가를 요청하지 않았습니다");
		}
		Map<String, Object> body = ok.body();
		if (body.get("publication") != null) {
			return body.get("batchId") + "은(는) 이미 게시가 결정된 주라 재평가할 수 없습니다.";
		}
		Map<String, Object> small = body.get("small") instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
		String code = issue(new AdminConfirmations.Pending(AdminConfirmations.Command.RECOVER, week.sunday().toString(),
				null, false), fromId);
		return "[재평가 확인] " + body.get("batchId") + " (일요일 " + week.sunday() + ")\n"
				+ "실패 " + small.get("failed") + " · 미접수 " + small.get("notSubmitted") + " · 대기 " + small.get("pending")
				+ "인 기업을 다시 평가하고, 같은 배치에서 새 선정 ID로 다시 선정합니다. 이전 시도는 남습니다.\n"
				+ confirmLine(code);
	}

	// --- /evaluate, /publish (backend #57) ---

	/** The Sunday asked for, or the coming one (today if it is Sunday) in KST, as the manual run's API defaults to. */
	private LocalDate comingSunday(String date) {
		return date == null
				? LocalDate.ofInstant(clock.instant(), KST).with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
				: sunday(date);
	}

	/** Screens and runs a week that has not run (the schedule did not, or its record was cleared), after confirmation. */
	private String evaluate(String date, long fromId) {
		LocalDate sunday = comingSunday(date);
		if (sunday == null) {
			return "날짜는 2026-12-27처럼 일요일로 씁니다.";
		}
		AdminApi.Answer answer = api.status(sunday);
		if (answer instanceof AdminApi.Ok ok && ok.body().get("claimedAt") != null) {
			return ok.body().get("batchId") + "(일요일 " + sunday + ")은(는) 이미 평가를 실행한 주입니다. "
					+ "실패분은 게시 결정 전에 /recover " + sunday + " 로 다시 돌립니다.";
		}
		if (!(answer instanceof AdminApi.Ok)
				&& !(answer instanceof AdminApi.Failed failed && "BATCH_NOT_FOUND".equals(failed.error()))) {
			return failure(answer, "상태를 읽지 못해 평가를 요청하지 않았습니다");
		}
		String code = issue(new AdminConfirmations.Pending(AdminConfirmations.Command.EVALUATE, sunday.toString(), null,
				false), fromId);
		return "[평가 실행 확인] 일요일 " + sunday + " 주\n"
				+ "지금 선별하고, 평가 대상(최대 30곳)마다 실제 모델로 Small을, 그 뒤 Large를 한 번 부릅니다. 비용이 듭니다.\n"
				+ "결과는 지금부터 24시간 동안 모으고, 끝나면 EVALUATION_FINISHED(실패하면 EVALUATION_FAILED)로 알립니다. "
				+ "게시는 끝난 뒤 /publish " + sunday + " 로 합니다.\n"
				+ confirmLine(code);
	}

	/**
	 * Decides the week now, after confirmation. The decision is made once per batch, so a week without a finished
	 * current selection, still running or already decided gets no code; one that cannot be published says it will be
	 * held for good.
	 */
	@SuppressWarnings("unchecked")
	private String publish(String date, long fromId) {
		LocalDate sunday = comingSunday(date);
		if (sunday == null) {
			return "날짜는 2026-12-27처럼 일요일로 씁니다.";
		}
		AdminApi.Answer answer = api.status(sunday);
		if (!(answer instanceof AdminApi.Ok ok)) {
			return failure(answer, "상태를 읽지 못해 게시를 요청하지 않았습니다");
		}
		Map<String, Object> body = ok.body();
		Object batchId = body.get("batchId");
		if (body.get("publication") instanceof Map<?, ?> publication) {
			return batchId + "은(는) 이미 게시가 결정됐습니다(" + publication.get("decision") + "). 다시 결정하지 않습니다.";
		}
		if (Boolean.TRUE.equals(body.get("running"))) {
			return batchId + "은(는) 평가가 아직 진행 중입니다. 끝난 뒤(EVALUATION_FINISHED) 다시 요청하세요.";
		}
		List<?> selections = body.get("selections") instanceof List<?> list ? list : List.of();
		Map<String, Object> current = selections.stream()
				.filter(item -> item instanceof Map<?, ?> row && Boolean.TRUE.equals(row.get("current")))
				.map(item -> (Map<String, Object>) item).findFirst().orElse(null);
		if (current == null) {
			return batchId + "은(는) 아직 선정이 없습니다. 지금 게시하면 보류로 확정되므로 요청하지 않았습니다.";
		}
		if (!"COMPLETED".equals(current.get("status"))) {
			return batchId + "의 현재 선정 " + current.get("selectionId") + "이(가) 아직 " + current.get("status")
					+ "입니다. COMPLETED가 된 뒤 다시 요청하세요.";
		}
		boolean publishable = Boolean.TRUE.equals(current.get("publishable"));
		String code = issue(new AdminConfirmations.Pending(AdminConfirmations.Command.PUBLISH, sunday.toString(), null,
				false), fromId);
		return "[게시 확인] " + batchId + " (일요일 " + sunday + ")\n"
				+ "현재 선정 " + current.get("selectionId") + ": " + current.get("status") + " · " + text(current.get("completion"))
				+ " · " + text(current.get("batchResult")) + " · 게시 가능 " + (publishable ? "예" : "아니오") + "\n"
				+ (publishable ? "지금 게시를 결정하고 채널에 보냅니다. 결정은 이 주에 한 번뿐이라 되돌릴 수 없습니다.\n"
						: "게시할 수 없는 결과라 지금 결정하면 보류(HELD)로 확정되고 채널에는 아무것도 올라가지 않습니다. "
								+ "되돌릴 수 없습니다. 다시 돌리려면 /recover " + sunday + " 를 먼저 쓰세요.\n")
				+ confirmLine(code);
	}

	private static String evaluated(String sunday, AdminApi.Answer answer) {
		if (answer instanceof AdminApi.Ok ok) {
			return "평가를 시작했습니다: " + ok.body().get("batchId") + " · 대상 " + ok.body().get("companies") + "곳 · 가격일 "
					+ ok.body().get("priceDate") + "\n끝나면 EVALUATION_FINISHED(실패하면 EVALUATION_FAILED)로 알립니다.";
		}
		return notDone(answer, "평가", "평가를 시작하지 못했습니다", "/status " + sunday + " 로");
	}

	private static String published(String sunday, AdminApi.Answer answer) {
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

	// --- /resend ---

	private String resend(String selectionId, long fromId) {
		AdminApi.Answer answer = api.publication(selectionId);
		if (!(answer instanceof AdminApi.Ok ok)) {
			return failure(answer, "게시 상태를 읽지 못해 재게시를 요청하지 않았습니다");
		}
		Object status = ok.body().get("status");
		if ("POSTED".equals(status)) {
			return selectionId + "은(는) 이미 채널에 게시됐습니다. 다시 보내지 않습니다.";
		}
		if ("FAILED".equals(status)) {
			String code = issue(new AdminConfirmations.Pending(AdminConfirmations.Command.RESEND, selectionId, null, false),
					fromId);
			return "[재게시 확인] " + selectionId + "\n게시가 실패(FAILED)해 채널에 올라가지 않았습니다. 같은 글을 채널에 한 번 다시 보냅니다.\n"
					+ confirmLine(code);
		}
		if ("UNKNOWN".equals(status)) {
			String code = issue(new AdminConfirmations.Pending(AdminConfirmations.Command.RESEND, selectionId, null, true),
					fromId);
			return "[재게시 확인] " + selectionId + "\n게시 여부를 알 수 없습니다(UNKNOWN). 먼저 채널에 이 글이 없는지 직접 확인하세요. "
					+ "글이 있으면 실행하지 마세요. 두 번 올라갑니다.\n채널에 없음을 확인했다면 " + confirmLine(code);
		}
		return selectionId + "은(는) 아직 게시 중(" + status + ")입니다. 끝난 뒤 다시 요청하세요.";
	}

	// --- /revoke ---

	private String revoke(String reportId, String reason, long fromId) {
		String code = issue(new AdminConfirmations.Pending(AdminConfirmations.Command.REVOKE, reportId, reason, false),
				fromId);
		return "[리포트 폐기 확인] " + reportId + "\n사유: " + reason + "\n이 리포트 링크를 영구히 막습니다. 되돌릴 수 없습니다.\n"
				+ confirmLine(code);
	}

	// --- /confirm ---

	private String confirm(String code, long fromId) {
		AdminConfirmations.Use use = confirmations.use(code.toUpperCase(Locale.ROOT), fromId, now());
		if (use instanceof AdminConfirmations.Refused refused) {
			return switch (refused.reason()) {
				case NOT_FOUND -> "없는 확인 코드입니다.";
				case OTHER_USER -> "다른 관리자가 요청한 확인 코드입니다. 요청한 관리자만 확인할 수 있습니다.";
				case USED -> "이미 쓴 확인 코드입니다. 다시 실행하지 않습니다.";
				case EXPIRED -> "만료된 확인 코드입니다. 명령을 다시 요청하세요.";
			};
		}
		AdminConfirmations.Pending pending = ((AdminConfirmations.Granted) use).pending();
		return switch (pending.command()) {
			case RECOVER -> recovered(pending.target(), api.recover(LocalDate.parse(pending.target())));
			case EVALUATE -> evaluated(pending.target(), api.evaluate(LocalDate.parse(pending.target())));
			case PUBLISH -> published(pending.target(), api.publish(LocalDate.parse(pending.target())));
			case RESEND -> resent(pending.target(), api.resend(pending.target(), pending.confirmedNotPosted()));
			case REVOKE -> revoked(api.revoke(pending.target(), pending.reason()));
		};
	}

	private static String recovered(String sunday, AdminApi.Answer answer) {
		if (answer instanceof AdminApi.Ok ok) {
			return "재평가를 시작했습니다: " + ok.body().get("batchId") + "\n다시 평가: " + list(ok.body().get("retrying"))
					+ "\n결과 대기: " + list(ok.body().get("waiting")) + "\n끝나면 관리자 알림으로 결과를 알립니다.";
		}
		return notDone(answer, "재평가", "재평가를 시작하지 못했습니다", "/status " + sunday + " 로");
	}

	private static String resent(String selectionId, AdminApi.Answer answer) {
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

	private static String revoked(AdminApi.Answer answer) {
		if (answer instanceof AdminApi.Ok ok) {
			return "리포트를 폐기했습니다: " + ok.body().get("reportId") + " (" + ok.body().get("selectionId") + ") "
					+ time(ok.body().get("revokedAt"));
		}
		return notDone(answer, "폐기", "리포트를 폐기하지 못했습니다", "/status로");
	}

	// --- shared ---

	private String issue(AdminConfirmations.Pending pending, long fromId) {
		return confirmations.issue(pending, fromId, now(), confirmTtl);
	}

	private String confirmLine(String code) {
		String until = now().plus(confirmTtl).atZoneSameInstant(KST).format(DateTimeFormatter.ofPattern("HH:mm"));
		return until + "(KST)까지 /confirm " + code + " 를 보내면 실행합니다. 코드는 한 번만 쓸 수 있습니다.";
	}

	/**
	 * A command's answer that is not a success. An unanswered command may have run, so it is not called a failure:
	 * the admin checks first ({@code check} is what to check, with its particle).
	 */
	private static String notDone(AdminApi.Answer answer, String request, String what, String check) {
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

	private static String reason(AdminApi.Failed failed) {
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

	private static String usage(String form) {
		return "사용법: " + form;
	}

	private static LocalDate sunday(String date) {
		try {
			LocalDate parsed = LocalDate.parse(date);
			return parsed.getDayOfWeek() == DayOfWeek.SUNDAY ? parsed : null;
		} catch (DateTimeParseException ex) {
			return null;
		}
	}

	private static String time(Object iso) {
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

	private static String text(Object value) {
		return value == null ? "-" : value.toString();
	}

	private static String detail(Object errorCode, Object reviewReason) {
		Object detail = errorCode != null ? errorCode : reviewReason;
		return detail == null ? "" : " (" + detail + ")";
	}

	private static String list(Object items) {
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

	private OffsetDateTime now() {
		return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
	}
}
