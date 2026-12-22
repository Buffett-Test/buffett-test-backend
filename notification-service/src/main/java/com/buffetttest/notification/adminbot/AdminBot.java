package com.buffetttest.notification.adminbot;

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
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.buffetttest.notification.quote.DailyQuote;
import com.buffetttest.notification.telegram.TelegramClient;

/**
 * The admin chat's commands (backend #50, #57): {@code /status}, {@code /evaluate}, {@code /recover},
 * {@code /publish}, {@code /resend}, {@code /revoke}, {@code /quote}, {@code /confirm} and {@code /help}. Each answer is one plain-text message of at most 4096 characters, with IDs but
 * never a report link or token. The irreversible commands only show what would happen and a one-time code;
 * {@code /confirm <code>} from the same admin within the time limit runs the command, once. An admin API that does
 * not answer is not called again: the admin checks with {@code /status}.
 */
@Component
class AdminBot implements AdminCommands {

	private static final Logger log = LoggerFactory.getLogger(AdminBot.class);
	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	private final AdminApi api;
	private final AdminConfirmations confirmations;
	private final TelegramClient telegram;
	private final DailyQuote quotes;
	private final Duration confirmTtl;
	private final Clock clock;

	@Autowired
	AdminBot(AdminApi api, AdminConfirmations confirmations, TelegramClient telegram, DailyQuote quotes,
			@Value("${telegram.admin-bot.confirm-ttl:PT5M}") Duration confirmTtl) {
		this(api, confirmations, telegram, quotes, confirmTtl, Clock.systemUTC());
	}

	AdminBot(AdminApi api, AdminConfirmations confirmations, TelegramClient telegram, DailyQuote quotes,
			Duration confirmTtl, Clock clock) {
		this.api = api;
		this.confirmations = confirmations;
		this.telegram = telegram;
		this.quotes = quotes;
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
		TelegramClient.Result sent = telegram.send(String.valueOf(message.chatId()), AdminReplies.fit(reply));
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
			case "/status" -> parts.length > 2 ? AdminReplies.usage("/status [일요일]") : status(first);
			case "/recover" -> parts.length > 2 ? AdminReplies.usage("/recover [일요일]") : recover(first, message.fromId());
			case "/evaluate" -> parts.length > 2 ? AdminReplies.usage("/evaluate [일요일]") : evaluate(first, message.fromId());
			case "/publish" -> parts.length > 2 ? AdminReplies.usage("/publish [일요일]") : publish(first, message.fromId());
			case "/resend" -> first == null || rest != null ? AdminReplies.usage("/resend <선정 ID>") : resend(first, message.fromId());
			case "/revoke" -> first == null || rest == null ? AdminReplies.usage("/revoke <리포트 ID> <사유>")
					: revoke(first, rest, message.fromId());
			case "/quote" -> first != null ? AdminReplies.usage("/quote") : quote(message.fromId());
			case "/confirm" -> first == null || rest != null ? AdminReplies.usage("/confirm <코드>") : confirm(first, message.fromId());
			case "/help", "/start" -> AdminReplies.HELP;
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
			case AdminApi.Ok ok -> AdminReplies.statusText(week.sunday(), ok.body());
			case AdminApi.Answer other -> AdminReplies.failure(other, "상태를 읽지 못했습니다");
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

	// --- /recover ---

	private String recover(String date, long fromId) {
		Week week = week(date);
		if (week.error() != null) {
			return week.error();
		}
		if (!(week.answer() instanceof AdminApi.Ok ok)) {
			return AdminReplies.failure(week.answer(), "상태를 읽지 못해 재평가를 요청하지 않았습니다");
		}
		WeekStatus status = WeekStatus.of(ok.body());
		if (status.decided()) {
			return status.batchId() + "은(는) 이미 게시가 결정된 주라 재평가할 수 없습니다.";
		}
		Map<?, ?> small = ok.body().get("small") instanceof Map<?, ?> map ? map : Map.of();
		String code = issue(new AdminConfirmations.Pending(AdminConfirmations.Command.RECOVER, week.sunday().toString(),
				null, false), fromId);
		return "[재평가 확인] " + status.batchId() + " (일요일 " + week.sunday() + ")\n"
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
		if (answer instanceof AdminApi.Ok ok && WeekStatus.of(ok.body()).claimed()) {
			return WeekStatus.of(ok.body()).batchId() + "(일요일 " + sunday + ")은(는) 이미 평가를 실행한 주입니다. "
					+ "실패분은 게시 결정 전에 /recover " + sunday + " 로 다시 돌립니다.";
		}
		if (!(answer instanceof AdminApi.Ok)
				&& !(answer instanceof AdminApi.Failed failed && "BATCH_NOT_FOUND".equals(failed.error()))) {
			return AdminReplies.failure(answer, "상태를 읽지 못해 평가를 요청하지 않았습니다");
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
	private String publish(String date, long fromId) {
		LocalDate sunday = comingSunday(date);
		if (sunday == null) {
			return "날짜는 2026-12-27처럼 일요일로 씁니다.";
		}
		AdminApi.Answer answer = api.status(sunday);
		if (!(answer instanceof AdminApi.Ok ok)) {
			return AdminReplies.failure(answer, "상태를 읽지 못해 게시를 요청하지 않았습니다");
		}
		WeekStatus status = WeekStatus.of(ok.body());
		if (status.decided()) {
			return status.batchId() + "은(는) 이미 게시가 결정됐습니다(" + status.decision() + "). 다시 결정하지 않습니다.";
		}
		if (status.running()) {
			return status.batchId() + "은(는) 평가가 아직 진행 중입니다. 끝난 뒤(EVALUATION_FINISHED) 다시 요청하세요.";
		}
		WeekStatus.Selection current = status.current();
		if (current == null) {
			return status.batchId() + "은(는) 아직 선정이 없습니다. 지금 게시하면 보류로 확정되므로 요청하지 않았습니다.";
		}
		if (!current.completed()) {
			return status.batchId() + "의 현재 선정 " + current.selectionId() + "이(가) 아직 " + current.status()
					+ "입니다. COMPLETED가 된 뒤 다시 요청하세요.";
		}
		String code = issue(new AdminConfirmations.Pending(AdminConfirmations.Command.PUBLISH, sunday.toString(), null,
				false), fromId);
		return "[게시 확인] " + status.batchId() + " (일요일 " + sunday + ")\n"
				+ "현재 선정 " + current.selectionId() + ": " + current.status() + " · " + AdminReplies.text(current.completion())
				+ " · " + AdminReplies.text(current.batchResult()) + " · 게시 가능 " + (current.publishable() ? "예" : "아니오") + "\n"
				+ (current.publishable() ? "지금 게시를 결정하고 채널에 보냅니다. 결정은 이 주에 한 번뿐이라 되돌릴 수 없습니다.\n"
						: "게시할 수 없는 결과라 지금 결정하면 보류(HELD)로 확정되고 채널에는 아무것도 올라가지 않습니다. "
								+ "되돌릴 수 없습니다. 다시 돌리려면 /recover " + sunday + " 를 먼저 쓰세요.\n")
				+ confirmLine(code);
	}

	// --- /resend ---

	private String resend(String selectionId, long fromId) {
		AdminApi.Answer answer = api.publication(selectionId);
		if (!(answer instanceof AdminApi.Ok ok)) {
			return AdminReplies.failure(answer, "게시 상태를 읽지 못해 재게시를 요청하지 않았습니다");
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

	// --- /quote ---

	/** Shows a random quote; the code holds the very post shown, so nothing else can go out. */
	private String quote(long fromId) {
		String post = quotes.random();
		if (post == null) {
			return "보낼 수 있는 명언이 없거나 봇 토큰·채널이 설정되지 않았습니다.";
		}
		String code = issue(new AdminConfirmations.Pending(AdminConfirmations.Command.QUOTE, post, null, false), fromId);
		return "[명언 발송 확인] 아래 글을 채널에 바로 올립니다. 다른 글을 고르려면 /quote 를 다시 보내세요.\n\n" + post + "\n\n"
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
			case RECOVER -> AdminReplies.recovered(pending.target(), api.recover(LocalDate.parse(pending.target())));
			case EVALUATE -> AdminReplies.evaluated(pending.target(), api.evaluate(LocalDate.parse(pending.target())));
			case PUBLISH -> AdminReplies.published(pending.target(), api.publish(LocalDate.parse(pending.target())));
			case RESEND -> AdminReplies.resent(pending.target(), api.resend(pending.target(), pending.confirmedNotPosted()));
			case QUOTE -> AdminReplies.quoted(quotes.sendNow(pending.target()));
			case REVOKE -> AdminReplies.revoked(api.revoke(pending.target(), pending.reason()));
		};
	}

	// --- shared ---

	private String issue(AdminConfirmations.Pending pending, long fromId) {
		return confirmations.issue(pending, fromId, now(), confirmTtl);
	}

	private String confirmLine(String code) {
		String until = now().plus(confirmTtl).atZoneSameInstant(KST).format(DateTimeFormatter.ofPattern("HH:mm"));
		return until + "(KST)까지 /confirm " + code + " 를 보내면 실행합니다. 코드는 한 번만 쓸 수 있습니다.";
	}

	private static LocalDate sunday(String date) {
		try {
			LocalDate parsed = LocalDate.parse(date);
			return parsed.getDayOfWeek() == DayOfWeek.SUNDAY ? parsed : null;
		} catch (DateTimeParseException ex) {
			return null;
		}
	}

	private OffsetDateTime now() {
		return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
	}
}
