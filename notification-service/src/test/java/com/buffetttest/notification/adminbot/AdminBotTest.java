package com.buffetttest.notification.adminbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.core.type.TypeReference;
import com.buffetttest.notification.quote.DailyQuote;
import com.buffetttest.notification.telegram.TelegramClient;
import com.buffetttest.notification.Examples;

/**
 * B08-02: the admin commands, their two-step confirmation and the replies. The admin APIs and Telegram are Mockito
 * doubles; the one-time codes live in an in-memory stand-in for V3.
 */
class AdminBotTest {

	private static final long CHAT = -1001234L;
	private static final long ADMIN = 111L;
	private static final long OTHER_ADMIN = 222L;
	/** Monday 2026-12-21 10:00 KST: the latest Sunday is 2026-12-20. */
	private static final Instant MONDAY = Instant.parse("2026-12-21T01:00:00Z");
	private static final LocalDate SUNDAY = LocalDate.parse("2026-12-20");

	private final AdminApi api = mock(AdminApi.class);
	private final TelegramClient telegram = mock(TelegramClient.class);
	private final DailyQuote quotes = mock(DailyQuote.class);
	private final MemoryConfirmations confirmations = new MemoryConfirmations();
	private final MutableClock clock = new MutableClock(MONDAY);
	private final AdminBot bot = new AdminBot(api, confirmations, telegram, quotes, Duration.ofMinutes(5), clock);
	private long nextUpdate = 1;

	private String say(long from, String text) {
		return bot.answer(new AdminCommands.Message(nextUpdate++, CHAT, from, text, clock.instant()));
	}

	private String say(String text) {
		return say(ADMIN, text);
	}

	private static String code(String reply) {
		int at = reply.indexOf("/confirm ");
		return reply.substring(at + "/confirm ".length(), at + "/confirm ".length() + 6);
	}

	// --- plain commands ---

	@Test
	void helpListsTheCommandsAndOtherTextIsNotAnswered() {
		assertEquals(AdminReplies.HELP, say("/help"));
		assertEquals(AdminReplies.HELP, say("/help@buffett_admin_bot"));
		assertTrue(say("/frobnicate").startsWith("알 수 없는 명령"));
		assertNull(say("좋은 아침입니다"));
		assertEquals("사용법: /revoke <리포트 ID> <사유>", say("/revoke RPT-1"));
		assertEquals("사용법: /resend <선정 ID>", say("/resend"));
		verifyNoInteractions(api);
	}

	@Test
	void statusWithoutADateShowsTheLatestWeekAndFallsBackOneWeekOnce() {
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(contractStatus()));
		assertTrue(say("/status").startsWith("[주간 상태] 2026-W52 (일요일 2026-12-20)"));
		verify(api).status(SUNDAY);

		// Sunday before 09:00 KST: this week's batch does not exist yet, so the week before is shown.
		clock.set(Instant.parse("2026-12-26T23:30:00Z"));
		LocalDate thisSunday = LocalDate.parse("2026-12-27");
		when(api.status(thisSunday)).thenReturn(new AdminApi.Failed(404, "BATCH_NOT_FOUND"));
		assertTrue(say("/status").contains("(일요일 2026-12-20)"));
		verify(api).status(thisSunday);
		verify(api, times(2)).status(SUNDAY);

		when(api.status(SUNDAY.minusWeeks(1))).thenReturn(new AdminApi.Failed(404, "BATCH_NOT_FOUND"));
		assertEquals("상태를 읽지 못했습니다: 그 주의 배치가 없습니다.", say("/status 2026-12-13"));
		assertEquals("날짜는 2026-12-27처럼 일요일로 씁니다.", say("/status 2026-12-21"));
	}

	@Test
	void theStatusReplyHasTheIdsTheAdminNeedsButNoLinkAndFitsOneMessage() {
		String text = AdminReplies.statusText(SUNDAY, contractStatus());

		assertTrue(text.contains("Small: 30곳 중 완료 28 · 실패 1 · 대기 0 · 미접수 1"), text);
		assertTrue(text.contains("- 000660 SK하이닉스: FAILED (LLM_UNAVAILABLE) · 시도 2"), text);
		assertFalse(text.contains("005930"), "completed companies are not listed");
		assertTrue(text.contains("SEL-2026W52-2 (현재)"), text);
		assertTrue(text.contains("게시 결정: HELD (NOT_PUBLISHABLE)"), text);
		assertTrue(text.contains("RPT-2026W52-1 (SEL-2026W52-1)"), text);
		assertFalse(text.contains("http"));
		assertFalse(text.toLowerCase().contains("token"));

		Map<String, Object> huge = contractStatus();
		List<Map<String, Object>> companies = new ArrayList<>();
		for (int i = 0; i < 400; i++) {
			companies.add(Map.of("companyId", String.format("%06d", i), "name", "실패한 회사 이름이 긴 회사 " + i,
					"status", "FAILED", "attempts", 2, "errorCode", "LLM_UNAVAILABLE"));
		}
		((Map<String, Object>) huge.get("small")).put("companies", companies);
		String cut = AdminReplies.statusText(SUNDAY, huge);
		assertTrue(cut.length() <= AdminReplies.MAX_TEXT);
		assertTrue(cut.endsWith("… (길어서 생략)"));
	}

	@Test
	void theReplyGoesToTheAdminChatAsOneMessage() {
		when(telegram.send(anyString(), anyString())).thenReturn(new TelegramClient.Posted(1));
		bot.handle(new AdminCommands.Message(9, CHAT, ADMIN, "/help", MONDAY));
		bot.handle(new AdminCommands.Message(10, CHAT, ADMIN, "고마워요", MONDAY));

		verify(telegram).send(String.valueOf(CHAT), AdminReplies.HELP);
		verify(telegram, times(1)).send(anyString(), anyString());
	}

	// --- /recover ---

	@Test
	void recoverOnlyIssuesACodeAndConfirmRunsItOnce() {
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(undecided()));
		String asked = say("/recover");

		assertTrue(asked.startsWith("[재평가 확인] 2026-W52 (일요일 2026-12-20)"), asked);
		assertTrue(asked.contains("10:05(KST)까지 /confirm "), asked);
		verify(api, never()).recover(any());

		when(api.recover(SUNDAY)).thenReturn(new AdminApi.Ok(Map.of("batchId", "2026-W52",
				"retrying", List.of("000660"), "waiting", List.of())));
		String code = code(asked);
		assertTrue(say("/confirm " + code.toLowerCase()).startsWith("재평가를 시작했습니다: 2026-W52\n다시 평가: 000660"));
		assertEquals("이미 쓴 확인 코드입니다. 다시 실행하지 않습니다.", say("/confirm " + code));
		verify(api, times(1)).recover(SUNDAY);
	}

	// --- /quote ---

	@Test
	void quoteShowsARandomPostAndSendsThatVeryPostOnceAfterConfirmation() {
		when(quotes.random()).thenReturn("첫째 글", "둘째 글");
		String asked = say("/quote");
		assertTrue(asked.startsWith("[명언 발송 확인]"), asked);
		assertTrue(asked.contains("첫째 글"), asked);
		assertTrue(say("/quote").contains("둘째 글"));
		verify(quotes, never()).sendNow(any());

		when(quotes.sendNow("첫째 글")).thenReturn(new TelegramClient.Posted(1));
		assertTrue(say(OTHER_ADMIN, "/confirm " + code(asked)).startsWith("다른 관리자가"));
		assertEquals("명언을 채널에 올렸습니다.", say("/confirm " + code(asked)));
		assertTrue(say("/confirm " + code(asked)).startsWith("이미 쓴 확인 코드"));
		verify(quotes, times(1)).sendNow(any());
		verifyNoInteractions(api);
	}

	@Test
	void quoteGetsNoCodeWhenNothingCanBeSentAndTakesNoArgument() {
		when(quotes.random()).thenReturn(null);
		String reply = say("/quote");
		assertTrue(reply.startsWith("보낼 수 있는 명언이 없거나"), reply);
		assertFalse(reply.contains("/confirm"));
		assertEquals("사용법: /quote", say("/quote 39"));
	}

	@Test
	void aQuoteThatWasNotPostedSaysSo() {
		when(quotes.random()).thenReturn("글");
		when(quotes.sendNow("글")).thenReturn(new TelegramClient.Rejected(400), new TelegramClient.Lost("timeout"));
		assertTrue(say("/confirm " + code(say("/quote"))).contains("채널에 올라가지 않았습니다"));
		assertTrue(say("/confirm " + code(say("/quote"))).contains("채널을 확인하기 전에는 다시 보내지 마세요"));
	}

	// --- /evaluate, /publish (backend #57) ---

	@Test
	void evaluateDefaultsToTheComingSundayAndRunsOnlyAfterConfirmation() {
		LocalDate coming = LocalDate.parse("2026-12-27");
		when(api.status(coming)).thenReturn(new AdminApi.Failed(404, "BATCH_NOT_FOUND"));

		String asked = say("/evaluate");
		assertTrue(asked.startsWith("[평가 실행 확인] 일요일 2026-12-27 주"), asked);
		assertTrue(asked.contains("실제 모델"), asked);
		assertTrue(asked.contains("/publish 2026-12-27"), asked);
		verify(api, never()).evaluate(any());

		when(api.evaluate(coming)).thenReturn(new AdminApi.Ok(Map.of("batchId", "2026-W52", "companies", 30,
				"priceDate", "2026-12-25", "asOf", "2026-12-26T09:00+09:00")));
		String started = say("/confirm " + code(asked));
		assertTrue(started.startsWith("평가를 시작했습니다: 2026-W52 · 대상 30곳"), started);
		assertTrue(started.contains("EVALUATION_FINISHED"), started);
		verify(api, times(1)).evaluate(coming);
	}

	@Test
	void aWeekAlreadyRunOrANonSundayGetsNoEvaluateCode() {
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(undecided()));
		assertTrue(say("/evaluate 2026-12-20").contains("이미 평가를 실행한 주"));
		assertEquals("날짜는 2026-12-27처럼 일요일로 씁니다.", say("/evaluate 2026-12-21"));
		assertEquals("날짜는 2026-12-27처럼 일요일로 씁니다.", say("/publish 12월20일"));
		assertEquals("사용법: /evaluate [일요일]", say("/evaluate 2026-12-20 now"));
		assertTrue(confirmations.codes.isEmpty());

		// Claimed between the code and the confirmation: the API's code is explained.
		when(api.status(LocalDate.parse("2026-12-27"))).thenReturn(new AdminApi.Failed(404, "BATCH_NOT_FOUND"));
		String asked = say("/evaluate 2026-12-27");
		when(api.evaluate(any())).thenReturn(new AdminApi.Failed(409, "ALREADY_CLAIMED"));
		assertEquals("평가를 시작하지 못했습니다: 이미 평가를 실행한 주입니다.", say("/confirm " + code(asked)));
	}

	@Test
	void publishShowsTheCurrentSelectionAndRunsOnlyAfterConfirmation() {
		Map<String, Object> ready = undecided();
		current(ready).put("publishable", true);
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(ready));

		String asked = say("/publish 2026-12-20");
		assertTrue(asked.startsWith("[게시 확인] 2026-W52 (일요일 2026-12-20)\n"
				+ "현재 선정 SEL-2026W52-2: COMPLETED · PARTIAL · SELECTED · 게시 가능 예"), asked);
		verify(api, never()).publish(any());

		when(api.publish(SUNDAY)).thenReturn(new AdminApi.Ok(decision("CANDIDATES", null)));
		String done = say("/confirm " + code(asked));
		assertTrue(done.startsWith("게시를 결정했습니다: 2026-W52 · CANDIDATES · SEL-2026W52-2"), done);
		assertTrue(done.contains("PUBLISHED"), done);
		verify(api, times(1)).publish(SUNDAY);
	}

	@Test
	void aSelectionThatCannotBePublishedSaysItWillBeHeldForGood() {
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(undecided()));

		String asked = say("/publish 2026-12-20");
		assertTrue(asked.contains("게시 가능 아니오"), asked);
		assertTrue(asked.contains("보류(HELD)로 확정"), asked);
		assertTrue(asked.contains("/recover 2026-12-20"), asked);

		when(api.publish(SUNDAY)).thenReturn(new AdminApi.Ok(decision("HELD", "NOT_PUBLISHABLE")));
		assertTrue(say("/confirm " + code(asked)).contains("보류로 확정돼 채널에 올리지 않습니다"));
	}

	@Test
	void publishGetsNoCodeBeforeTheSelectionIsDoneOrAfterTheDecision() {
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(contractStatus()));
		assertTrue(say("/publish 2026-12-20").contains("이미 게시가 결정됐습니다(HELD)"));

		Map<String, Object> running = undecided();
		running.put("running", true);
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(running));
		assertTrue(say("/publish 2026-12-20").contains("평가가 아직 진행 중"));

		Map<String, Object> none = undecided();
		none.put("selections", List.of());
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(none));
		assertTrue(say("/publish 2026-12-20").contains("아직 선정이 없습니다"));

		Map<String, Object> waiting = undecided();
		current(waiting).put("status", "ACCEPTED");
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(waiting));
		assertTrue(say("/publish 2026-12-20").contains("아직 ACCEPTED입니다"));

		when(api.status(SUNDAY)).thenReturn(new AdminApi.Failed(404, "BATCH_NOT_FOUND"));
		assertEquals("상태를 읽지 못해 게시를 요청하지 않았습니다: 그 주의 배치가 없습니다.", say("/publish 2026-12-20"));
		assertTrue(confirmations.codes.isEmpty());
		verify(api, never()).publish(any());
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> current(Map<String, Object> status) {
		return ((List<Map<String, Object>>) status.get("selections")).stream()
				.filter(row -> Boolean.TRUE.equals(row.get("current"))).findFirst().orElseThrow();
	}

	private static Map<String, Object> decision(String decision, String holdReason) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("batchId", "2026-W52");
		body.put("decision", decision);
		body.put("selectionId", "SEL-2026W52-2");
		body.put("holdReason", holdReason);
		body.put("delivered", true);
		body.put("deliveryFailed", false);
		return body;
	}

	@Test
	void aDecidedWeekGetsNoCode() {
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(contractStatus()));
		assertEquals("2026-W52은(는) 이미 게시가 결정된 주라 재평가할 수 없습니다.", say("/recover 2026-12-20"));
		assertTrue(confirmations.codes.isEmpty());
	}

	@Test
	void aCodeIsRefusedToAnotherAdminAfterFiveMinutesAndWhenUnknown() {
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(undecided()));
		String code = code(say("/recover"));

		assertEquals("다른 관리자가 요청한 확인 코드입니다. 요청한 관리자만 확인할 수 있습니다.", say(OTHER_ADMIN, "/confirm " + code));
		assertEquals("없는 확인 코드입니다.", say("/confirm ZZZZZZ"));
		clock.set(MONDAY.plus(Duration.ofMinutes(5)));
		assertEquals("만료된 확인 코드입니다. 명령을 다시 요청하세요.", say("/confirm " + code));
		verify(api, never()).recover(any());
	}

	@Test
	void anUnansweredCallIsNotRepeatedAndARefusalIsExplained() {
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Ok(undecided()));
		when(api.recover(SUNDAY)).thenReturn(new AdminApi.NoAnswer());
		String reply = say("/confirm " + code(say("/recover")));

		assertEquals("재평가 요청을 보냈지만 응답을 받지 못했습니다. 이미 실행됐을 수 있습니다. /status 2026-12-20 로 확인하기 전에는 다시 요청하지 마세요.", reply);
		verify(api, times(1)).recover(SUNDAY);

		when(api.recover(SUNDAY)).thenReturn(new AdminApi.Failed(409, "RECOVERY_RUNNING"));
		assertEquals("재평가를 시작하지 못했습니다: 이 주의 재평가가 이미 진행 중입니다.", say("/confirm " + code(say("/recover"))));
		when(api.recover(SUNDAY)).thenReturn(new AdminApi.NotSent());
		assertEquals("재평가를 시작하지 못했습니다: 서비스에 연결하지 못했습니다. 실행되지 않았습니다.", say("/confirm " + code(say("/recover"))));
		verify(api, times(3)).recover(SUNDAY);
	}

	@Test
	void anUnansweredEvaluateIsNotCalledAFailureAndPointsToItsWeek() {
		when(api.status(SUNDAY)).thenReturn(new AdminApi.Failed(404, "BATCH_NOT_FOUND"));
		when(api.evaluate(SUNDAY)).thenReturn(new AdminApi.NoAnswer());
		String reply = say("/confirm " + code(say("/evaluate 2026-12-20")));

		assertEquals("평가 요청을 보냈지만 응답을 받지 못했습니다. 이미 실행됐을 수 있습니다. /status 2026-12-20 로 확인하기 전에는 다시 요청하지 마세요.", reply);
		verify(api, times(1)).evaluate(SUNDAY);
	}

	// --- /resend ---

	@Test
	void aFailedPostIsResentWithoutAndAnUnknownOneWithTheChannelCheck() {
		when(api.publication("SEL-F")).thenReturn(new AdminApi.Ok(Map.of("status", "FAILED")));
		when(api.publication("SEL-U")).thenReturn(new AdminApi.Ok(Map.of("status", "UNKNOWN")));
		when(api.resend(anyString(), anyBoolean())).thenReturn(new AdminApi.Ok(Map.of("selectionId", "SEL",
				"resend", 1, "status", "POSTED")));

		String failed = say("/resend SEL-F");
		String unknown = say("/resend SEL-U");
		assertTrue(unknown.contains("먼저 채널에 이 글이 없는지 직접 확인하세요"), unknown);
		verify(api, never()).resend(anyString(), anyBoolean());

		assertEquals("SEL-F 재게시 1회차: 채널에 게시했습니다.", say("/confirm " + code(failed)));
		say("/confirm " + code(unknown));
		verify(api).resend("SEL-F", false);
		verify(api).resend("SEL-U", true);
	}

	@Test
	void aPostedOrInProgressPostGetsNoCode() {
		when(api.publication("SEL-P")).thenReturn(new AdminApi.Ok(Map.of("status", "POSTED")));
		when(api.publication("SEL-A")).thenReturn(new AdminApi.Ok(Map.of("status", "ACCEPTED")));
		when(api.publication("SEL-X")).thenReturn(new AdminApi.Failed(404, "PUBLICATION_NOT_FOUND"));

		assertEquals("SEL-P은(는) 이미 채널에 게시됐습니다. 다시 보내지 않습니다.", say("/resend SEL-P"));
		assertEquals("SEL-A은(는) 아직 게시 중(ACCEPTED)입니다. 끝난 뒤 다시 요청하세요.", say("/resend SEL-A"));
		assertEquals("게시 상태를 읽지 못해 재게시를 요청하지 않았습니다: 그 선정 ID의 게시가 없습니다.", say("/resend SEL-X"));
		assertTrue(confirmations.codes.isEmpty());
	}

	@Test
	void aResendThatIsLostAgainSaysNotToSendIt() {
		when(api.publication("SEL-F")).thenReturn(new AdminApi.Ok(Map.of("status", "FAILED")));
		when(api.resend("SEL-F", false)).thenReturn(new AdminApi.Ok(Map.of("selectionId", "SEL-F", "resend", 2,
				"status", "UNKNOWN", "errorCode", "TELEGRAM_RESPONSE_LOST")));

		assertEquals("SEL-F 재게시 2회차: 게시 여부를 알 수 없습니다(TELEGRAM_RESPONSE_LOST). 채널을 확인하기 전에는 다시 보내지 마세요.",
				say("/confirm " + code(say("/resend SEL-F"))));
	}

	// --- /revoke ---

	@Test
	void revokeKeepsTheReasonUntilConfirmed() {
		String asked = say("/revoke RPT-2026W52-1 링크가 외부에 퍼짐");
		assertTrue(asked.contains("사유: 링크가 외부에 퍼짐"), asked);
		verify(api, never()).revoke(anyString(), anyString());

		when(api.revoke(eq("RPT-2026W52-1"), anyString())).thenReturn(new AdminApi.Ok(Map.of("reportId", "RPT-2026W52-1",
				"selectionId", "SEL-2026W52-1", "revokedAt", "2026-12-21T10:01:00+09:00")));
		assertEquals("리포트를 폐기했습니다: RPT-2026W52-1 (SEL-2026W52-1) 2026-12-21 10:01", say("/confirm " + code(asked)));
		verify(api).revoke("RPT-2026W52-1", "링크가 외부에 퍼짐");
	}

	// --- fixtures ---

	/** The status answer of the backend #50 contract (A's comment), with real-looking values. */
	static Map<String, Object> contractStatus() {
		return Examples.JSON.readValue("""
				{
				  "batchId": "2026-W52", "asOf": "2026-12-19T09:00:00+09:00", "priceDate": "2026-12-18",
				  "claimedAt": "2026-12-20T09:00:00+09:00", "publicationCutoff": "2026-12-21T09:00:00+09:00",
				  "running": false,
				  "small": {"total": 30, "completed": 28, "failed": 1, "pending": 0, "notSubmitted": 1,
				    "companies": [
				      {"companyId": "005930", "name": "삼성전자", "status": "COMPLETED", "attempts": 1, "reviewReason": null, "errorCode": null},
				      {"companyId": "000660", "name": "SK하이닉스", "status": "FAILED", "attempts": 2, "reviewReason": null, "errorCode": "LLM_UNAVAILABLE"},
				      {"companyId": "035720", "name": "카카오", "status": "NOT_SUBMITTED", "attempts": 0, "reviewReason": null, "errorCode": null}
				    ]},
				  "selections": [
				    {"selectionId": "SEL-2026W52-1", "beganAt": "2026-12-20T10:00:00+09:00", "status": "COMPLETED", "completion": "PARTIAL",
				     "batchResult": "SELECTED", "publishable": false, "current": false, "recordedByCutoff": true},
				    {"selectionId": "SEL-2026W52-2", "beganAt": "2026-12-20T12:00:00+09:00", "status": "COMPLETED", "completion": "PARTIAL",
				     "batchResult": "SELECTED", "publishable": false, "current": true, "recordedByCutoff": true}
				  ],
				  "publication": {"decision": "HELD", "selectionId": "SEL-2026W52-2", "holdReason": "NOT_PUBLISHABLE",
				                  "holdIssues": ["PARTIAL"], "decidedAt": "2026-12-21T09:00:00+09:00", "delivered": true, "deliveryFailed": false},
				  "notification": null,
				  "reports": [{"reportId": "RPT-2026W52-1", "selectionId": "SEL-2026W52-1", "issuedAt": "2026-12-20T11:00:00+09:00", "revokedAt": null}]
				}""", new TypeReference<LinkedHashMap<String, Object>>() {});
	}

	private static Map<String, Object> undecided() {
		Map<String, Object> body = contractStatus();
		body.put("publication", null);
		return body;
	}

	/** V3 {@code admin_confirmation} in memory, with the same rules as its SQL. */
	static final class MemoryConfirmations extends AdminConfirmations {

		record Row(Pending pending, long by, OffsetDateTime expires, boolean used) {}

		final Map<String, Row> codes = new LinkedHashMap<>();

		MemoryConfirmations() {
			super(null);
		}

		@Override
		String issue(Pending pending, long requestedBy, OffsetDateTime now, Duration ttl) {
			String code = String.format("C%05d", codes.size() + 1).replace('0', 'A').replace('1', 'B');
			codes.put(code, new Row(pending, requestedBy, now.plus(ttl), false));
			return code;
		}

		@Override
		Use use(String code, long userId, OffsetDateTime now) {
			Row row = codes.get(code);
			if (row == null) {
				return new Refused(Reason.NOT_FOUND);
			}
			if (row.by() != userId) {
				return new Refused(Reason.OTHER_USER);
			}
			if (row.used()) {
				return new Refused(Reason.USED);
			}
			if (!row.expires().isAfter(now)) {
				return new Refused(Reason.EXPIRED);
			}
			codes.put(code, new Row(row.pending(), row.by(), row.expires(), true));
			return new Granted(row.pending());
		}
	}

	static final class MutableClock extends Clock {
		private Instant now;

		MutableClock(Instant now) {
			this.now = now;
		}

		void set(Instant instant) {
			now = instant;
		}

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}
	}
}
