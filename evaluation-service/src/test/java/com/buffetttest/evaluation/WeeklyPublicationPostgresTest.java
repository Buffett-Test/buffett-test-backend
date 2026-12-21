package com.buffetttest.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import com.buffetttest.evaluation.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.EvaluationBatchStore.TerminalResult;

/**
 * B04: the Monday 09:00 publication decision, its record and the hand-over to the notification service, against an
 * isolated PostgreSQL schema and a loopback stand-in for the notification service (no Telegram).
 */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class WeeklyPublicationPostgresTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
	private static final EvaluationBatch BATCH = new EvaluationBatch("2026-W51", WINDOW.asOf(), List.of());
	private static final OffsetDateTime T0 = OffsetDateTime.parse("2026-12-20T12:00:00+09:00");
	private static final OffsetDateTime CUTOFF = WINDOW.publicationCutoff();
	private static final Map<String, Object> META = Map.of("contractVersion", 2, "batchId", "2026-W51",
			"asOf", "2026-12-19T09:00:00+09:00", "variant", "D0", "timeMode", "STRICT");

	private Flyway flyway;
	private boolean migrated;
	private JdbcClient jdbc;
	private TransactionTemplate transaction;
	private EvaluationBatchStore store;
	private PublicationRecords records;
	private ReportService reports;
	private final AtomicReference<Instant> now = new AtomicReference<>(CUTOFF.toInstant());

	private HttpServer notification;
	/** What the stand-in notification service has accepted, by selectionId. */
	private final Map<String, String> accepted = new ConcurrentHashMap<>();
	private final List<String> calls = Collections.synchronizedList(new ArrayList<>());
	private final List<Map<String, Object>> alerts = Collections.synchronizedList(new ArrayList<>());
	/** Next POST answers: "202", "LOST_AFTER_STORE" (stored, no answer), "LOST" (not stored, no answer), "503", "409". */
	private final List<String> postAnswers = Collections.synchronizedList(new ArrayList<>());
	private volatile boolean getUnavailable;
	private WeeklyPublication publication;

	@BeforeEach
	void setUp() throws IOException {
		String url = requiredEnvironment("B02_TEST_JDBC_URL");
		if (!url.startsWith("jdbc:postgresql://")) {
			throw new IllegalArgumentException("Tests require an explicit PostgreSQL JDBC URL");
		}
		URI target = URI.create(url.substring("jdbc:".length()));
		if (!"127.0.0.1".equals(target.getHost()) || target.getPort() <= 5432
				|| !"/buffett_b02_test".equals(target.getPath()) || target.getRawUserInfo() != null
				|| target.getRawQuery() != null || target.getRawFragment() != null) {
			throw new IllegalArgumentException("Use the isolated buffett_b02_test database on a dedicated loopback port");
		}
		String user = requiredEnvironment("B02_TEST_JDBC_USER");
		String password = requiredEnvironment("B02_TEST_JDBC_PASSWORD");
		String schema = "b04_" + UUID.randomUUID().toString().replace("-", "");
		flyway = Flyway.configure().dataSource(url, user, password)
				.schemas(schema).defaultSchema(schema).cleanDisabled(false).load();
		flyway.migrate();
		migrated = true;
		DriverManagerDataSource dataSource = new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password);
		jdbc = JdbcClient.create(dataSource);
		transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
		store = new EvaluationBatchStore(jdbc, JSON);
		records = new PublicationRecords(jdbc, JSON);
		Clock clock = new Clock() {
			public ZoneId getZone() { return ZoneOffset.UTC; }
			public Clock withZone(ZoneId zone) { return this; }
			public Instant instant() { return now.get(); }
		};
		var clients = org.mockito.Mockito.mock(EvaluationClients.class);
		org.mockito.Mockito.when(clients.getSnapshot(org.mockito.ArgumentMatchers.anyString()))
				.thenReturn(Map.of("snapshotId", "SN-A", "sources", List.of()));
		reports = new ReportService(store, new ReportStore(jdbc, JSON), clients, new ReportTokens(ReportTest.KEY),
				"https://buffett.example", clock);
		transaction.executeWithoutResult(status ->
				store.stageWeeklyPlan(new WeeklyEvaluationPlan(BATCH, WINDOW, LocalDate.parse("2026-12-18"), List.of("A"))));
		startNotification();
		publication = new WeeklyPublication(store, records, reports,
				new NotificationClient("http://127.0.0.1:" + notification.getAddress().getPort()), clock);
	}

	@AfterEach
	void tearDown() {
		if (notification != null) {
			notification.stop(0);
		}
		if (migrated) {
			flyway.clean();
		}
	}

	// --- decision ---

	@Test
	void aPublishableResultIsPublishedOnceWithItsReportLinkAndBecomesLastWeeksCandidates() {
		recordSelection("SEL-1", "FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()));

		publication.run(CUTOFF.toInstant());

		PublicationRecords.Decision decision = records.find(BATCH.batchId()).orElseThrow();
		assertEquals(List.of("CANDIDATES", "SEL-1"), List.of(decision.decision(), decision.selectionId()));
		Map<String, Object> request = decision.request();
		assertEquals(reports.publication(BATCH.batchId(), CUTOFF).orElseThrow(), request,
				"the request is the one built from the issued report");
		assertTrue(((String) request.get("reportUrl")).startsWith("https://buffett.example/r/"));
		assertNotNull(decision.deliveredAt());
		assertEquals(List.of("GET SEL-1", "POST SEL-1"), calls);
		assertEquals(request, JSON.readValue(accepted.get("SEL-1"), new TypeReference<Map<String, Object>>() {}));
		assertTrue(alerts.isEmpty());

		now.set(CUTOFF.plusMinutes(5).toInstant());
		publication.run(now.get());
		assertEquals(2, calls.size(), "a delivered publication is not handed over again");
		assertEquals(decision, records.find(BATCH.batchId()).orElseThrow());

		WeeklyEvaluationWindow next = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-27"));
		assertEquals(List.of("A"), new PreviousWeekCandidates(records).before(next));
		assertEquals(List.of(), new PreviousWeekCandidates(records).before(WINDOW));
	}

	@Test
	void onlyTheAdminLearnsHowManyCompaniesWereEvaluatedWhenAPartialResultIsPublished() {
		recordPartial(true, 2, 1);

		publication.run(CUTOFF.toInstant());
		now.set(CUTOFF.plusMinutes(5).toInstant());
		publication.run(now.get());

		PublicationRecords.Decision decision = records.find(BATCH.batchId()).orElseThrow();
		assertEquals("CANDIDATES", decision.decision());
		assertNotNull(decision.deliveredAt());
		assertEquals(Set.of("selectionId", "kind", "reportUrl", "asOf", "candidates"), decision.request().keySet());
		String report = jdbc.sql("SELECT report::text FROM evaluation_report").query(String.class).single();
		assertFalse(report.contains("total") || report.contains("counts"), report);
		assertEquals(1, alerts.size(), "once per batch");
		assertEquals("PUBLISHED_PARTIAL", alerts.get(0).get("kind"));
		assertNull(alerts.get(0).get("reason"));
		assertEquals("일부 기업의 평가가 빠진 채 후보를 게시합니다. 평가 대상 30곳 중 27곳 평가(실패 2·미평가 0·재검토 1)",
				alerts.get(0).get("detail"));
	}

	@Test
	void aHeldPartialResultTellsTheAdminHowManyCompaniesWereEvaluated() {
		recordPartial(false, 5, 0);

		publication.run(CUTOFF.toInstant());

		assertEquals("Large 결과가 PARTIAL·SELECTED라 게시하지 않았습니다. 평가 대상 30곳 중 25곳 평가(실패 5·미평가 0·재검토 0)",
				alerts.get(0).get("detail"));
	}

	@Test
	void aNormalZeroWeekIsAnnouncedWithoutALink() {
		recordSelection("SEL-1", "FULL", "NO_CANDIDATES_AMONG_COMPARED",
				new SelectionVerification.Verification(false, true, List.of()));

		publication.run(CUTOFF.toInstant());

		PublicationRecords.Decision decision = records.find(BATCH.batchId()).orElseThrow();
		assertEquals("NO_CANDIDATES", decision.decision());
		assertTrue(decision.request().containsKey("reportUrl"));
		assertNull(decision.request().get("reportUrl"));
		assertEquals(List.of(), decision.request().get("candidates"));
		assertNotNull(decision.deliveredAt());
		assertEquals(List.of(), new PreviousWeekCandidates(records).before(new WeeklyEvaluationWindow(LocalDate.parse("2026-12-27"))));
	}

	@Test
	void aBlockedResultIsHeldWithoutAPublicationAndOnlyTheAdminIsAlertedOnce() {
		recordSelection("SEL-1", "PARTIAL", "SELECTED",
				new SelectionVerification.Verification(false, false, List.of("Large 집계가 기업별 판정과 다름")));

		publication.run(CUTOFF.toInstant());
		now.set(CUTOFF.plusMinutes(5).toInstant());
		publication.run(now.get());

		PublicationRecords.Decision decision = records.find(BATCH.batchId()).orElseThrow();
		assertEquals(List.of("HELD", "NOT_PUBLISHABLE"), List.of(decision.decision(), decision.holdReason()));
		assertEquals("SEL-1", decision.selectionId());
		assertTrue(decision.holdIssues().contains("Large 집계가 기업별 판정과 다름"), decision.holdIssues().toString());
		assertNull(decision.request());
		assertTrue(calls.stream().noneMatch(call -> call.startsWith("POST") || call.startsWith("GET")),
				"no publication request for a held week: " + calls);
		assertEquals(1, alerts.size());
		assertEquals(List.of("PUBLICATION_HELD", "2026-W51", "SEL-1", "NOT_PUBLISHABLE"),
				List.of(alerts.get(0).get("kind"), alerts.get(0).get("batchId"), alerts.get(0).get("selectionId"),
						alerts.get(0).get("reason")));
		assertFalse(String.valueOf(alerts.get(0)).contains("http"), "no report link in admin alerts");
		assertEquals(0, jdbc.sql("SELECT count(*) FROM evaluation_report").query(Integer.class).single());
	}

	@Test
	void aWeekWithoutARecordedCurrentResultIsHeld() {
		publication.run(CUTOFF.toInstant());
		PublicationRecords.Decision decision = records.find(BATCH.batchId()).orElseThrow();
		assertEquals(List.of("HELD", "NO_RESULT_BY_CUTOFF"), List.of(decision.decision(), decision.holdReason()));
		assertNull(decision.selectionId());
		assertEquals("NO_RESULT_BY_CUTOFF", alerts.get(0).get("reason"));
	}

	@Test
	void aReselectionRecordedByTheCutoffIsTheOnePublishedAndTheFirstSelectionIsKept() {
		recordSelection("SEL-1", "FULL", "SELECTED",
				new SelectionVerification.Verification(false, false, List.of("Large 집계가 기업별 판정과 다름")));
		Map<String, Object> reselection = new LinkedHashMap<>(store.selectionRequest("SEL-1"));
		reselection.put("selectionId", "SEL-2");
		transaction.executeWithoutResult(status -> store.beginSelection(BATCH.batchId(), "SEL-1", "SEL-2",
				reselection, T0.plusHours(2)));
		store.saveSelectionJob(BATCH.batchId(), "SEL-2", "JOB-SEL-2");
		store.recordSelectionResult(BATCH.batchId(), "SEL-2",
				new TerminalResult("COMPLETED", largeResult("SEL-2", "FULL", "SELECTED"), null, T0.plusHours(3)),
				new SelectionVerification.Verification(true, false, List.of()));

		publication.run(CUTOFF.toInstant());

		PublicationRecords.Decision decision = records.find(BATCH.batchId()).orElseThrow();
		assertEquals(List.of("CANDIDATES", "SEL-2"), List.of(decision.decision(), decision.selectionId()));
		assertEquals(List.of("GET SEL-2", "POST SEL-2"), calls);
		assertEquals("SN-A", store.selectionEntries("SEL-2").getFirst().snapshotId(), "the reselection keeps the pinned snapshot");
		assertEquals("COMPLETED", store.selectionResult("SEL-1").orElseThrow().status(), "the first selection stays");
	}

	@Test
	void aResultStoredAfterTheCutoffDoesNotCountAndIsKeptInternally() {
		begin("SEL-1");
		store.saveSelectionJob(BATCH.batchId(), "SEL-1", "JOB-L1");
		store.recordSelectionResult(BATCH.batchId(), "SEL-1",
				new TerminalResult("COMPLETED", largeResult("SEL-1", "FULL", "SELECTED"), null, CUTOFF.plusSeconds(1)),
				new SelectionVerification.Verification(true, false, List.of()));

		publication.run(CUTOFF.plusMinutes(5).toInstant());

		assertEquals("NO_RESULT_BY_CUTOFF", records.find(BATCH.batchId()).orElseThrow().holdReason());
		assertTrue(calls.stream().noneMatch(call -> call.startsWith("POST /")), calls.toString());
		assertEquals("COMPLETED", store.selectionResult("SEL-1").orElseThrow().status());
	}

	@Test
	void aResultRecordedWithoutTheCheckIsHeldAsNotVerified() {
		begin("SEL-1");
		store.saveSelectionJob(BATCH.batchId(), "SEL-1", "JOB-L1");
		store.recordSelectionResult(BATCH.batchId(), "SEL-1",
				new TerminalResult("COMPLETED", largeResult("SEL-1", "FULL", "SELECTED"), null, T0.plusHours(1)));

		publication.run(CUTOFF.toInstant());

		assertEquals("NOT_VERIFIED", records.find(BATCH.batchId()).orElseThrow().holdReason());
	}

	@Test
	void anOperatorCanPublishBeforeMondayOnceAndTheScheduleDoesNotSendItAgain() {
		recordSelection("SEL-1", "FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()));
		Instant sundayAfternoon = T0.plusHours(3).toInstant();
		now.set(sundayAfternoon);

		PublicationRecords.Decision decision = publication.publishNow(WINDOW, sundayAfternoon).orElseThrow();

		assertEquals(List.of("CANDIDATES", "SEL-1"), List.of(decision.decision(), decision.selectionId()));
		assertNotNull(decision.deliveredAt());
		assertEquals(List.of("GET SEL-1", "POST SEL-1"), calls);

		now.set(CUTOFF.toInstant());
		publication.run(CUTOFF.toInstant());
		assertEquals(2, calls.size(), "the Monday run finds the delivered decision and sends nothing");
	}

	@Test
	void anOperatorCanPublishAWeekWhoseResultWasRecordedAfterItsMonday() {
		OffsetDateTime wednesday = CUTOFF.plusDays(2);
		recordSelection("SEL-1", "FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()), wednesday);
		now.set(wednesday.plusHours(1).toInstant());

		PublicationRecords.Decision decision = publication.publishNow(WINDOW, now.get()).orElseThrow();

		assertEquals(List.of("CANDIDATES", "SEL-1"), List.of(decision.decision(), decision.selectionId()));
		assertNotNull(decision.deliveredAt());
		assertEquals(List.of("GET SEL-1", "POST SEL-1"), calls);
	}

	@Test
	void publishingAWeekWithoutABatchDecidesNothing() {
		var other = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-13"));
		assertTrue(publication.publishNow(other, other.asOf().toInstant()).isEmpty());
		assertTrue(calls.isEmpty());
	}

	@Test
	void nothingIsDecidedBeforeMondayNine() {
		recordSelection("SEL-1", "FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()));
		publication.run(CUTOFF.minusSeconds(1).toInstant());
		assertTrue(records.find(BATCH.batchId()).isEmpty());
		assertTrue(calls.isEmpty());
	}

	// --- hand-over ---

	@Test
	void aLostAnswerIsCheckedBeforeSendingAgainAndNotSentTwice() {
		recordSelection("SEL-1", "FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()));
		postAnswers.add("LOST_AFTER_STORE");

		publication.run(CUTOFF.toInstant());

		assertEquals(List.of("GET SEL-1", "POST SEL-1", "GET SEL-1"), calls);
		assertNotNull(records.find(BATCH.batchId()).orElseThrow().deliveredAt());
	}

	@Test
	void aRequestThatNeverArrivedIsSentAgainOnlyAfterTheNotificationServiceSaysItHasNone() {
		recordSelection("SEL-1", "FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()));
		postAnswers.add("LOST");
		getUnavailable = false;

		publication.run(CUTOFF.toInstant());
		assertNull(records.find(BATCH.batchId()).orElseThrow().deliveredAt());
		now.set(CUTOFF.plusMinutes(5).toInstant());
		publication.run(now.get());

		assertEquals(List.of("GET SEL-1", "POST SEL-1", "GET SEL-1", "GET SEL-1", "POST SEL-1"), calls);
		assertNotNull(records.find(BATCH.batchId()).orElseThrow().deliveredAt());
	}

	@Test
	void whenTheStatusCannotBeReadNothingIsSent() {
		recordSelection("SEL-1", "FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()));
		getUnavailable = true;

		publication.run(CUTOFF.toInstant());

		assertEquals(List.of("GET SEL-1"), calls);
		assertNull(records.find(BATCH.batchId()).orElseThrow().deliveredAt());
	}

	@Test
	void aPublicationNotHandedOverByTenIsRecordedAndReportedToTheAdmin() {
		recordSelection("SEL-1", "FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()));
		for (int i = 0; i < 20; i++) {
			postAnswers.add("503");
		}
		for (int minutes = 0; minutes < 60; minutes += 5) {
			now.set(CUTOFF.plusMinutes(minutes).toInstant());
			publication.run(now.get());
		}
		assertNull(records.find(BATCH.batchId()).orElseThrow().deliveryFailedAt());
		assertTrue(alerts.isEmpty());

		now.set(CUTOFF.plusHours(1).toInstant());
		publication.run(now.get());
		int callsAtTen = calls.size();
		now.set(CUTOFF.plusMinutes(65).toInstant());
		publication.run(now.get());

		PublicationRecords.Decision decision = records.find(BATCH.batchId()).orElseThrow();
		assertNotNull(decision.deliveryFailedAt());
		assertNull(decision.deliveredAt());
		assertEquals(callsAtTen, calls.size());
		assertEquals(1, alerts.size());
		assertEquals(List.of("DELIVERY_FAILED", "SEL-1"), List.of(alerts.get(0).get("kind"), alerts.get(0).get("selectionId")));
		assertEquals("CANDIDATES", decision.decision(), "the decision itself stays");
	}

	@Test
	void aRejectedRequestIsNotRetriedAndIsReported() {
		recordSelection("SEL-1", "FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()));
		postAnswers.add("409");

		publication.run(CUTOFF.toInstant());
		now.set(CUTOFF.plusMinutes(5).toInstant());
		publication.run(now.get());

		assertNotNull(records.find(BATCH.batchId()).orElseThrow().deliveryFailedAt());
		assertEquals(1, calls.stream().filter(call -> call.startsWith("POST SEL")).count());
		assertEquals("DELIVERY_FAILED", alerts.get(0).get("kind"));
	}

	// --- record ---

	@Test
	void theDecisionIsOnePerBatchAndNeverRewritten() {
		recordSelection("SEL-1", "FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()));
		publication.run(CUTOFF.toInstant());
		String before = jdbc.sql("SELECT to_jsonb(p)::text FROM evaluation_publication p").query(String.class).single();

		for (String statement : List.of(
				"UPDATE evaluation_publication SET decision = 'HELD', hold_reason = 'NOT_VERIFIED', request = NULL",
				"UPDATE evaluation_publication SET request = '{}'::jsonb",
				"UPDATE evaluation_publication SET decided_at = now()",
				"UPDATE evaluation_publication SET delivered_at = now()",
				"UPDATE evaluation_publication SET delivered_at = NULL",
				"DELETE FROM evaluation_publication",
				"TRUNCATE evaluation_publication",
				"INSERT INTO evaluation_publication (batch_id, decision, hold_reason, decided_at) VALUES ('2026-W51', 'HELD', 'NOT_VERIFIED', now())")) {
			assertThrows(DataAccessException.class, () -> jdbc.sql(statement).update(), statement);
		}
		assertEquals(before, jdbc.sql("SELECT to_jsonb(p)::text FROM evaluation_publication p").query(String.class).single());
		assertFalse(records.insert(new PublicationRecords.Decision(BATCH.batchId(), "HELD", null, "NOT_VERIFIED", List.of(),
				null, CUTOFF.plusMinutes(1), null, null)));
	}

	// --- helpers ---

	private void recordSelection(String selectionId, String completion, String batchResult,
			SelectionVerification.Verification verification) {
		recordSelection(selectionId, completion, batchResult, verification, T0.plusHours(1));
	}

	private void recordSelection(String selectionId, String completion, String batchResult,
			SelectionVerification.Verification verification, OffsetDateTime recordedAt) {
		begin(selectionId);
		store.saveSelectionJob(BATCH.batchId(), selectionId, "JOB-" + selectionId);
		store.recordSelectionResult(BATCH.batchId(), selectionId,
				new TerminalResult("COMPLETED", largeResult(selectionId, completion, batchResult), null, recordedAt),
				verification);
	}

	private void recordPartial(boolean publishable, int failed, int reviewRequired) {
		begin("SEL-1");
		store.saveSelectionJob(BATCH.batchId(), "SEL-1", "JOB-SEL-1");
		Map<String, Object> result = largeResult("SEL-1", "PARTIAL", "SELECTED");
		result.put("counts", Map.of("total", 30, "failed", failed, "notEvaluated", 0, "reviewRequired", reviewRequired));
		store.recordSelectionResult(BATCH.batchId(), "SEL-1", new TerminalResult("COMPLETED", result, null, T0.plusHours(1)),
				new SelectionVerification.Verification(publishable, false, List.of()));
	}

	private void begin(String selectionId) {
		transaction.executeWithoutResult(status -> store.pinSmall(BATCH.batchId(), "A", "SN-A", "EV-A"));
		store.saveSmallJob("EV-A", "JOB-A");
		Map<String, Object> document = Map.of("meta", META, "companyId", "A", "evaluationId", "EV-A", "snapshotId", "SN-A",
				"comparability", Map.of("status", "COMPARABLE", "timeStatus", "VERIFIED", "reason", "fixture"));
		store.recordSmallResult("EV-A", new TerminalResult("COMPLETED", document, null, T0), null);
		transaction.executeWithoutResult(status -> store.beginSelection(BATCH.batchId(), null, selectionId,
				BATCH.selectionRequest(selectionId, List.of(new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED,
						document, null))), T0));
	}

	private static Map<String, Object> largeResult(String selectionId, String completion, String batchResult) {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("meta", META);
		result.put("selectionId", selectionId);
		result.put("completion", completion);
		result.put("batchResult", batchResult);
		boolean selected = "SELECTED".equals(batchResult);
		result.put("verdicts", List.of(Map.of("companyId", "A", "evaluationId", "EV-A",
				"verdict", selected ? "CANDIDATE" : "NOT_APPLICABLE", "reason", "fixture")));
		result.put("notCompared", List.of());
		result.put("candidates", selected ? List.of(Map.of("companyId", "A", "evaluationId", "EV-A",
				"selectionReason", "근거 [A/E01]", "shareSummary", "한 줄 요약")) : List.of());
		return result;
	}

	private void startNotification() throws IOException {
		notification = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		notification.createContext("/v1/publications", exchange -> {
			String path = exchange.getRequestURI().getPath();
			if ("GET".equals(exchange.getRequestMethod())) {
				String selectionId = path.substring("/v1/publications/".length());
				calls.add("GET " + selectionId);
				if (getUnavailable) {
					send(exchange, 503, "{}");
				} else if (accepted.containsKey(selectionId)) {
					send(exchange, 200, "{\"selectionId\":\"" + selectionId + "\",\"status\":\"POSTED\",\"postedAt\":null,"
							+ "\"attempts\":1,\"error\":null}");
				} else {
					send(exchange, 404, "{\"error\":\"PUBLICATION_NOT_FOUND\"}");
				}
				return;
			}
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			String selectionId = (String) JSON.readValue(body, Map.class).get("selectionId");
			calls.add("POST " + selectionId);
			String answer = postAnswers.isEmpty() ? "202" : postAnswers.remove(0);
			switch (answer) {
				case "LOST_AFTER_STORE" -> {
					accepted.put(selectionId, body);
					exchange.close();
				}
				case "LOST" -> exchange.close();
				case "503" -> send(exchange, 503, "{}");
				case "409" -> send(exchange, 409, "{\"error\":\"PUBLICATION_CONFLICT\"}");
				default -> {
					accepted.put(selectionId, body);
					send(exchange, 202, "{\"selectionId\":\"" + selectionId + "\",\"status\":\"ACCEPTED\"}");
				}
			}
		});
		notification.createContext("/v1/admin-alerts", exchange -> {
			calls.add("ALERT");
			alerts.add(JSON.readValue(exchange.getRequestBody().readAllBytes(), new TypeReference<Map<String, Object>>() {}));
			exchange.sendResponseHeaders(202, -1);
			exchange.close();
		});
		notification.start();
	}

	private static void send(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	private static String requiredEnvironment(String key) {
		String value = System.getenv(key);
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(key + " is required for the isolated PostgreSQL tests");
		}
		return value;
	}
}
