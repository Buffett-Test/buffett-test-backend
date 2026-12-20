package com.buffetttest.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import com.buffetttest.evaluation.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.EvaluationBatchStore.SmallTarget;
import com.buffetttest.evaluation.EvaluationBatchStore.TerminalResult;

@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class EvaluationBatchStorePostgresTest {

	private static final EvaluationBatch BATCH = new EvaluationBatch("2026-W51",
			OffsetDateTime.parse("2026-12-19T09:00:00+09:00"), List.of());

	private static final OffsetDateTime T0 = OffsetDateTime.parse("2026-12-20T12:00:00+09:00");

	private static final Map<String, Object> META = Map.of("contractVersion", 2, "batchId", "2026-W51",
			"asOf", "2026-12-19T09:00:00+09:00", "variant", "D0", "timeMode", "STRICT");

	private Flyway flyway;
	private JdbcClient jdbc;
	private TransactionTemplate transaction;
	private EvaluationBatchStore store;
	private boolean migrated;

	@BeforeEach
	void migrateIsolatedSchema() {
		String url = requiredEnvironment("B02_TEST_JDBC_URL");
		if (!url.startsWith("jdbc:postgresql://")) {
			throw new IllegalArgumentException("B02 tests require an explicit PostgreSQL JDBC URL");
		}
		URI target = URI.create(url.substring("jdbc:".length()));
		if (!"127.0.0.1".equals(target.getHost()) || target.getPort() <= 5432
				|| !"/buffett_b02_test".equals(target.getPath()) || target.getRawUserInfo() != null
				|| target.getRawQuery() != null || target.getRawFragment() != null) {
			throw new IllegalArgumentException("Use the isolated buffett_b02_test database on a dedicated loopback port");
		}
		String user = requiredEnvironment("B02_TEST_JDBC_USER");
		String password = requiredEnvironment("B02_TEST_JDBC_PASSWORD");
		String schema = "b02_" + UUID.randomUUID().toString().replace("-", "");
		flyway = Flyway.configure().dataSource(url, user, password)
				.schemas(schema).defaultSchema(schema).cleanDisabled(false).load();
		flyway.migrate();
		migrated = true;
		DriverManagerDataSource dataSource = new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password);
		jdbc = JdbcClient.create(dataSource);
		transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
		store = new EvaluationBatchStore(jdbc, JsonMapper.builder().build());
		store.register(BATCH, LocalDate.parse("2026-12-18"));
	}

	@AfterEach
	void cleanIsolatedSchema() {
		if (migrated) {
			flyway.clean();
		}
	}

	@Test
	void screenedPlanKeepsItsScreeningRecordAndIsDetectedBeforeTheClaim() {
		WeeklyEvaluationWindow window = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
		WeeklyEvaluationPlan plan = new WeeklyEvaluationPlan(BATCH, window, LocalDate.parse("2026-12-18"), List.of("B", "A"));
		Map<String, Object> screening = Map.of("target", 30, "shortfall", Map.of("count", 28, "reason", "only 2 eligible"));
		assertTrue(!store.hasWeeklyPlan(window));

		transaction.executeWithoutResult(status -> store.stageWeeklyPlan(plan, screening));
		transaction.executeWithoutResult(status -> store.stageWeeklyPlan(plan, screening));

		assertTrue(store.hasWeeklyPlan(window));
		assertEquals(28, jdbc.sql("SELECT (screening -> 'shortfall' ->> 'count')::int FROM evaluation_weekly_plan WHERE batch_id = :b")
				.param("b", BATCH.batchId()).query(Integer.class).single());
		assertEquals(List.of("B", "A"), store.claimWeeklyPlan(window, window.evaluationAt()).orElseThrow().companyIds());
	}

	@Test
	void anOperatorClaimsTheWeekBeforeSundayOnceAndTheScheduleFindsNothingLeft() {
		WeeklyEvaluationWindow window = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
		WeeklyEvaluationPlan plan = new WeeklyEvaluationPlan(BATCH, window, LocalDate.parse("2026-12-18"), List.of("A", "B"));
		transaction.executeWithoutResult(status -> store.stageWeeklyPlan(plan));
		OffsetDateTime saturdayNight = window.asOf().plusHours(12);

		assertTrue(store.claimWeeklyPlan(window, saturdayNight).isEmpty(), "the schedule still waits for Sunday 09:00");
		assertEquals(plan, store.claimWeeklyPlan(window, saturdayNight, true).orElseThrow());
		assertTrue(store.claimWeeklyPlan(window, saturdayNight, true).isEmpty());
		assertTrue(store.claimWeeklyPlan(window, window.evaluationAt()).isEmpty());
		assertEquals(saturdayNight.toInstant(), jdbc.sql("SELECT claimed_at FROM evaluation_weekly_plan WHERE batch_id = :b")
				.param("b", BATCH.batchId()).query(OffsetDateTime.class).single().toInstant(), "the real claim time is kept");
	}

	@Test
	void weeklyPlanHasOneClaimEvenWhenTwoSchedulersReachTheSameSunday() throws Exception {
		WeeklyEvaluationWindow window = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
		WeeklyEvaluationPlan plan = new WeeklyEvaluationPlan(BATCH, window, LocalDate.parse("2026-12-18"), List.of("A", "B"));
		transaction.executeWithoutResult(status -> store.stageWeeklyPlan(plan));
		transaction.executeWithoutResult(status -> store.stageWeeklyPlan(plan));
		assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status ->
				store.stageWeeklyPlan(new WeeklyEvaluationPlan(BATCH, window, LocalDate.parse("2026-12-18"), List.of("B")))));
		assertTrue(store.claimWeeklyPlan(window, window.evaluationAt().minusSeconds(1)).isEmpty());

		try (var workers = Executors.newFixedThreadPool(2)) {
			var begin = new CountDownLatch(1);
			var first = workers.submit(() -> {
				begin.await();
				return transaction.execute(status -> store.claimWeeklyPlan(window, window.evaluationAt()));
			});
			var second = workers.submit(() -> {
				begin.await();
				return transaction.execute(status -> store.claimWeeklyPlan(window, window.evaluationAt()));
			});
			begin.countDown();
			var a = first.get(10, TimeUnit.SECONDS);
			var b = second.get(10, TimeUnit.SECONDS);
			assertEquals(1, a.stream().count() + b.stream().count());
			assertEquals(plan, a.orElseGet(b::orElseThrow));
		}
	}

	@Test
	void smallRecoveryKeepsPinnedSnapshotAndPriorAcknowledgement() {
		transaction.executeWithoutResult(status -> store.pinSmall(BATCH.batchId(), "A", "SN-original", "EV-original"));
		store.saveSmallJob("EV-original", "JOB-original");
		var repeated = transaction.execute(status -> store.pinSmall(BATCH.batchId(), "A", "SN-new", "EV-proposed"));
		assertNotNull(repeated);
		assertEquals("SN-original", repeated.snapshotId());
		assertEquals("EV-original", repeated.evaluationId());

		transaction.executeWithoutResult(status -> store.replaceSmallEvaluation(BATCH.batchId(), "A", "EV-original", "EV-recovery"));

		assertEquals("SN-original", store.smallTarget(BATCH.batchId(), "A").snapshotId());
		assertEquals("EV-recovery", store.smallTarget(BATCH.batchId(), "A").evaluationId());
		assertEquals("JOB-original", jdbc.sql("""
				SELECT job_id FROM evaluation_batch_small_attempt WHERE evaluation_id = 'EV-original'
				""").query(String.class).single());
		assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(
				status -> store.replaceSmallEvaluation(BATCH.batchId(), "A", "EV-original", "EV-stale")));
	}

	@Test
	void staleSelectionCannotAdvanceThePointerOrReuseAnIdWithDifferentInputs() {
		Map<String, Object> request = request("SEL-current");
		transaction.executeWithoutResult(status -> store.beginSelection(BATCH.batchId(), null, "SEL-current", request, T0));
		store.saveSelectionJob(BATCH.batchId(), "SEL-current", "JOB-current");
		transaction.executeWithoutResult(status -> store.beginSelection(BATCH.batchId(), null, "SEL-current", request, T0));
		assertEquals("JOB-current", store.selectionJobId(BATCH.batchId(), "SEL-current"));
		assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(
				status -> store.beginSelection(BATCH.batchId(), null, "SEL-current", Map.of("other", true), T0)));
		assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(
				status -> store.beginSelection(BATCH.batchId(), null, "SEL-outdated", request("SEL-outdated"), T0)));
		assertEquals(1, jdbc.sql("SELECT count(*) FROM evaluation_batch_selection").query(Integer.class).single());

		transaction.executeWithoutResult(
				status -> store.beginSelection(BATCH.batchId(), "SEL-current", "SEL-next", request("SEL-next"), T0.plusMinutes(1)));

		assertThrows(IllegalStateException.class, () -> store.requireCurrentSelection(BATCH.batchId(), "SEL-current"));
		store.requireCurrentSelection(BATCH.batchId(), "SEL-next");
	}

	private static final OffsetDateTime CUTOFF = OffsetDateTime.parse("2026-12-21T09:00:00+09:00");

	@Test
	void smallResultsAreWrittenOnceAndTheSupersededAttemptStaysInTheRecord() {
		transaction.executeWithoutResult(status -> store.pinSmall(BATCH.batchId(), "A", "SN-A", "EV-1"));
		var unacknowledged = failed(T0);
		assertThrows(IllegalStateException.class, () -> store.recordSmallResult("EV-1", unacknowledged, null));
		store.saveSmallJob("EV-1", "JOB-1");
		store.recordSmallResult("EV-1", unacknowledged, null);
		store.recordSmallResult("EV-1", failed(T0.plusMinutes(5)), null);
		assertThrows(IllegalStateException.class, () -> store.recordSmallResult("EV-1",
				new TerminalResult("COMPLETED", Map.of("evaluationId", "EV-1"), null, T0), null));

		transaction.executeWithoutResult(status -> store.replaceSmallEvaluation(BATCH.batchId(), "A", "EV-1", "EV-2"));
		store.saveSmallJob("EV-2", "JOB-2");
		store.recordSmallResult("EV-2", new TerminalResult("COMPLETED", Map.of("evaluationId", "EV-2"), null, T0.plusHours(1)),
				"review fixture");

		var history = store.smallHistory(BATCH.batchId());
		assertEquals(2, history.size());
		assertEquals(List.of("EV-1", "FAILED", false), List.of(history.get(0).evaluationId(), history.get(0).status(),
				history.get(0).current()));
		assertEquals(List.of("EV-2", "COMPLETED", true, "review fixture"), List.of(history.get(1).evaluationId(),
				history.get(1).status(), history.get(1).current(), history.get(1).reviewReason()));
		assertEquals("SN-A", store.smallTarget(BATCH.batchId(), "A").snapshotId());
		assertEquals(Map.of("A", new SmallTarget("SN-A", "EV-2", "JOB-2")), store.smallTargets(BATCH.batchId()));
	}

	@Test
	void theCurrentSelectionCountsOnlyWhenRecordedByTheCutoffAndAReselectionAfterItDoesNotReplaceIt() {
		Map<String, Object> request = request("SEL-1");
		begin(null, "SEL-1", request, T0);
		assertEquals(request, jdbc.sql("SELECT request FROM evaluation_batch_selection WHERE selection_id = 'SEL-1'")
				.query(String.class).optional().map(body -> JsonMapper.builder().build().readValue(body, Map.class)).orElseThrow());
		assertThrows(IllegalStateException.class, () -> store.recordSelectionResult(BATCH.batchId(), "SEL-1", completed("SEL-1", T0)));
		store.saveSelectionJob(BATCH.batchId(), "SEL-1", "JOB-L1");
		assertTrue(store.currentSelectionRecordedBy(BATCH.batchId(), CUTOFF).isEmpty());

		// Stored exactly at the cutoff still counts.
		store.recordSelectionResult(BATCH.batchId(), "SEL-1", completed("SEL-1", CUTOFF));
		store.recordSelectionResult(BATCH.batchId(), "SEL-1", completed("SEL-1", CUTOFF.plusMinutes(1)));
		assertThrows(IllegalStateException.class, () -> store.recordSelectionResult(BATCH.batchId(), "SEL-1", failed(CUTOFF)));
		assertEquals("SEL-1", store.currentSelectionRecordedBy(BATCH.batchId(), CUTOFF).orElseThrow().selectionId());

		// An operator reselects after the cutoff; its result is internal only.
		begin("SEL-1", "SEL-2", request("SEL-2"), CUTOFF.plusHours(2));
		store.saveSelectionJob(BATCH.batchId(), "SEL-2", "JOB-L2");
		store.recordSelectionResult(BATCH.batchId(), "SEL-2", completed("SEL-2", CUTOFF.plusHours(3)));

		assertEquals("SEL-1", store.currentSelectionRecordedBy(BATCH.batchId(), CUTOFF).orElseThrow().selectionId());
		var history = store.selectionHistory(BATCH.batchId(), CUTOFF);
		assertEquals(List.of("SEL-1", false, true, true), row(history.get(0)));
		assertEquals(List.of("SEL-2", true, false, false), row(history.get(1)));
	}

	@Test
	void aLateResultOfASupersededSelectionIsRecordedButNeverCounts() {
		begin(null, "SEL-1", request("SEL-1"), T0);
		store.saveSelectionJob(BATCH.batchId(), "SEL-1", "JOB-L1");
		begin("SEL-1", "SEL-2", request("SEL-2"), T0.plusHours(1));
		store.saveSelectionJob(BATCH.batchId(), "SEL-2", "JOB-L2");

		// The earlier attempt finishes before the cutoff, after it was replaced.
		store.recordSelectionResult(BATCH.batchId(), "SEL-1", completed("SEL-1", T0.plusHours(2)));
		assertTrue(store.currentSelectionRecordedBy(BATCH.batchId(), CUTOFF).isEmpty());
		assertEquals(Optional.of("JOB-L1"), store.acknowledgedSelectionJob(BATCH.batchId(), "SEL-1"));

		// The current attempt finishes one second after the cutoff.
		store.recordSelectionResult(BATCH.batchId(), "SEL-2", completed("SEL-2", CUTOFF.plusSeconds(1)));
		assertTrue(store.currentSelectionRecordedBy(BATCH.batchId(), CUTOFF).isEmpty());
		assertTrue(store.currentSelectionRecordedBy(BATCH.batchId(), CUTOFF.plusSeconds(1)).isPresent());
		var history = store.selectionHistory(BATCH.batchId(), CUTOFF);
		assertEquals(List.of("SEL-1", false, false, true), row(history.get(0)));
		assertEquals(List.of("SEL-2", true, true, false), row(history.get(1)));
	}

	// B03-01: Small and Large results are stored apart, tied to the pinned snapshot, and never rewritten.

	@Test
	void smallAndLargeResultsAreStoredApartAndReferenceThePinnedSnapshots() {
		Map<String, Object> largeResult = recordFirstSelection();

		var smalls = store.smallHistory(BATCH.batchId());
		assertEquals(Arrays.asList("A", "EV-A", "SN-A", "COMPLETED", "COMPARABLE", "VERIFIED", true), small(smalls.get(0)));
		assertEquals(Arrays.asList("B", "EV-B", "SN-B", "FAILED", null, null, true), small(smalls.get(1)));
		assertEquals(smallDocument("A", "EV-A", "SN-A", "COMPARABLE"), store.smallResult("EV-A").orElseThrow().result());
		assertEquals("LLM_RESULT_LOST", store.smallResult("EV-B").orElseThrow().error().get("code"));

		var entries = store.selectionEntries("SEL-1");
		assertEquals(Arrays.asList("A", "EV-A", "SN-A", "COMPLETED", "CANDIDATE"), entry(entries.get(0)));
		assertEquals(Arrays.asList("B", "EV-B", "SN-B", "FAILED", "FAILED"), entry(entries.get(1)));
		assertEquals(Arrays.asList("C", null, null, "NOT_EVALUATED", "NOT_EVALUATED"), entry(entries.get(2)));
		assertEquals("Small 실행 실패", entries.get(1).outcomeReason());

		var selection = store.selectionHistory(BATCH.batchId(), CUTOFF).getFirst();
		assertEquals(Arrays.asList("COMPLETED", "PARTIAL", "SELECTED", null),
				Arrays.asList(selection.status(), selection.completion(), selection.batchResult(), selection.outcomeIssue()));
		assertEquals(largeResult, store.selectionResult("SEL-1").orElseThrow().result());
	}

	@Test
	void reevaluationAndReselectionAddRecordsAndLeaveEarlierResultsUntouched() {
		recordFirstSelection();
		String earlierSmall = rows("evaluation_batch_small_attempt", "evaluation_id IN ('EV-A', 'EV-B')");
		String earlierSelection = rows("evaluation_batch_selection", "selection_id = 'SEL-1'");
		String earlierEntries = rows("evaluation_selection_entry", "selection_id = 'SEL-1'");

		// Re-evaluation of B: a new evaluationId on the snapshot pinned by the first attempt.
		transaction.executeWithoutResult(status -> store.replaceSmallEvaluation(BATCH.batchId(), "B", "EV-B", "EV-B2"));
		store.saveSmallJob("EV-B2", "JOB-B2");
		Map<String, Object> documentB2 = smallDocument("B", "EV-B2", "SN-B", "COMPARABLE");
		store.recordSmallResult("EV-B2", new TerminalResult("COMPLETED", documentB2, null, T0.plusHours(2)), null);
		assertEquals("SN-B", transaction.execute(status -> store.pinSmall(BATCH.batchId(), "B", "SN-other", "EV-other")).snapshotId());
		assertThrows(IllegalStateException.class, () -> store.recordSmallResult("EV-B",
				new TerminalResult("COMPLETED", smallDocument("B", "EV-B", "SN-B", "COMPARABLE"), null, T0.plusHours(2)), null));

		// Reselection: a new selectionId whose entries reference the current attempts. Normal zero candidates.
		begin("SEL-1", "SEL-2", BATCH.selectionRequest("SEL-2", List.of(
				new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED, smallDocument("A", "EV-A", "SN-A", "COMPARABLE"), null),
				new SelectionEntry("B", "EV-B2", "SN-B", RunStatus.COMPLETED, documentB2, null),
				new SelectionEntry("C", null, null, RunStatus.NOT_EVALUATED, null, null))), T0.plusHours(3));
		store.saveSelectionJob(BATCH.batchId(), "SEL-2", "JOB-L2");
		store.recordSelectionResult(BATCH.batchId(), "SEL-2", new TerminalResult("COMPLETED",
				largeResult("SEL-2", "PARTIAL", "NO_CANDIDATES_AMONG_COMPARED",
						List.of(verdict("A", "EV-A", "NOT_APPLICABLE"), verdict("B", "EV-B2", "NOT_APPLICABLE")),
						List.of(notCompared("C", null, "NOT_EVALUATED"))), null, T0.plusHours(4)));
		assertThrows(IllegalStateException.class, () -> store.recordSelectionResult(BATCH.batchId(), "SEL-1",
				new TerminalResult("COMPLETED", largeResult("SEL-1", "FULL", "NO_COMPARABLE", List.of(), List.of()), null, T0)));

		// A further reselection fails at the worker: kept apart from the normal zero-candidate result.
		begin("SEL-2", "SEL-3", BATCH.selectionRequest("SEL-3", List.of(
				new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED, smallDocument("A", "EV-A", "SN-A", "COMPARABLE"), null))),
				T0.plusHours(5));
		store.saveSelectionJob(BATCH.batchId(), "SEL-3", "JOB-L3");
		store.recordSelectionResult(BATCH.batchId(), "SEL-3", failed(T0.plusHours(6)));

		assertEquals(earlierSmall, rows("evaluation_batch_small_attempt", "evaluation_id IN ('EV-A', 'EV-B')"));
		assertEquals(earlierSelection, rows("evaluation_batch_selection", "selection_id = 'SEL-1'"));
		assertEquals(earlierEntries, rows("evaluation_selection_entry", "selection_id = 'SEL-1'"));

		var smallsOfB = store.smallHistory(BATCH.batchId()).stream().filter(attempt -> "B".equals(attempt.companyId())).toList();
		assertEquals(Arrays.asList("B", "EV-B", "SN-B", "FAILED", null, null, false), small(smallsOfB.get(0)));
		assertEquals(Arrays.asList("B", "EV-B2", "SN-B", "COMPLETED", "COMPARABLE", "VERIFIED", true), small(smallsOfB.get(1)));
		assertEquals(Arrays.asList("B", "EV-B", "SN-B", "FAILED", "FAILED"), entry(store.selectionEntries("SEL-1").get(1)));
		assertEquals(Arrays.asList("B", "EV-B2", "SN-B", "COMPLETED", "NOT_APPLICABLE"), entry(store.selectionEntries("SEL-2").get(1)));
		assertEquals(Arrays.asList("A", "EV-A", "SN-A", "COMPLETED", null), entry(store.selectionEntries("SEL-3").getFirst()));

		var history = store.selectionHistory(BATCH.batchId(), CUTOFF);
		assertEquals(Arrays.asList("SEL-1", "COMPLETED", "SELECTED", false), selection(history.get(0)));
		assertEquals(Arrays.asList("SEL-2", "COMPLETED", "NO_CANDIDATES_AMONG_COMPARED", false), selection(history.get(1)));
		assertEquals(Arrays.asList("SEL-3", "FAILED", null, true), selection(history.get(2)));
	}

	@Test
	void theDatabaseRejectsRewritingOrDeletingStoredResults() {
		recordFirstSelection();
		String before = everyRecord();
		List<String> statements = List.of(
				"UPDATE evaluation_batch_small_attempt SET result = '{}'::jsonb WHERE evaluation_id = 'EV-A'",
				"UPDATE evaluation_batch_small_attempt SET comparability_status = 'DATA_INSUFFICIENT' WHERE evaluation_id = 'EV-A'",
				"UPDATE evaluation_batch_small_attempt SET recorded_at = now() WHERE evaluation_id = 'EV-B'",
				"UPDATE evaluation_batch_small_attempt SET snapshot_id = 'SN-other' WHERE evaluation_id = 'EV-B'",
				"UPDATE evaluation_batch_small_attempt SET job_id = 'JOB-other' WHERE evaluation_id = 'EV-B'",
				"UPDATE evaluation_batch_target SET snapshot_id = 'SN-other' WHERE company_id = 'A'",
				"UPDATE evaluation_batch SET conditions = '[]'::jsonb || '[{\"conditionId\": \"C9\"}]'::jsonb",
				"UPDATE evaluation_batch_selection SET result = '{}'::jsonb WHERE selection_id = 'SEL-1'",
				"UPDATE evaluation_batch_selection SET batch_result = 'NO_COMPARABLE' WHERE selection_id = 'SEL-1'",
				"UPDATE evaluation_batch_selection SET request = '{}'::jsonb WHERE selection_id = 'SEL-1'",
				"UPDATE evaluation_selection_entry SET outcome = 'NOT_APPLICABLE' WHERE company_id = 'A'",
				"UPDATE evaluation_selection_entry SET evaluation_id = NULL, snapshot_id = NULL WHERE company_id = 'B'",
				"DELETE FROM evaluation_batch_small_attempt WHERE evaluation_id = 'EV-B'",
				"DELETE FROM evaluation_batch_target WHERE company_id = 'B'",
				"DELETE FROM evaluation_batch_selection WHERE selection_id = 'SEL-1'",
				"DELETE FROM evaluation_selection_entry",
				"TRUNCATE evaluation_selection_entry",
				// An entry cannot reference another company's Small attempt.
				"""
				INSERT INTO evaluation_selection_entry (batch_id, selection_id, position, company_id, evaluation_id,
				                                        snapshot_id, run_status) VALUES ('2026-W51', 'SEL-1', 9, 'D', 'EV-A', 'SN-A', 'COMPLETED')
				""");
		for (String statement : statements) {
			assertThrows(DataAccessException.class, () -> jdbc.sql(statement).update(), statement);
		}
		// A selection whose entry names a snapshot other than the one pinned to that Small attempt is not stored.
		assertThrows(DataAccessException.class, () -> begin("SEL-1", "SEL-wrong-snapshot", BATCH.selectionRequest(
				"SEL-wrong-snapshot", List.of(new SelectionEntry("A", "EV-A", "SN-B", RunStatus.COMPLETED, null, "fixture"))),
				T0.plusHours(2)));
		assertEquals(before, everyRecord());
		store.requireCurrentSelection(BATCH.batchId(), "SEL-1");
	}

	@Test
	void theRecomputedFlagsAndIssuesAreStoredOnceWithTheResult() {
		begin(null, "SEL-1", request("SEL-1"), T0);
		store.saveSelectionJob(BATCH.batchId(), "SEL-1", "JOB-L1");
		assertEquals(request("SEL-1"), store.selectionRequest("SEL-1"));
		assertThrows(IllegalArgumentException.class, () -> store.recordSelectionResult(BATCH.batchId(), "SEL-1",
				failed(CUTOFF), new SelectionVerification.Verification(false, false, List.of())));
		var blocked = new SelectionVerification.Verification(false, false, List.of("Large 집계가 기업별 판정과 다름"));
		store.recordSelectionResult(BATCH.batchId(), "SEL-1", completed("SEL-1", CUTOFF), blocked);

		var attempt = store.selectionHistory(BATCH.batchId(), CUTOFF).getFirst();
		assertEquals(Arrays.asList(false, false, blocked.issues()),
				Arrays.asList(attempt.publishable(), attempt.normalZeroCandidates(), attempt.verificationIssues()));
		var recorded = store.currentSelectionRecordedBy(BATCH.batchId(), CUTOFF).orElseThrow();
		assertEquals(Arrays.asList(false, false), Arrays.asList(recorded.publishable(), recorded.normalZeroCandidates()));

		String before = rows("evaluation_batch_selection", "true");
		for (String statement : List.of(
				"UPDATE evaluation_batch_selection SET publishable = true, verification_issues = '[]' WHERE selection_id = 'SEL-1'",
				"UPDATE evaluation_batch_selection SET verification_issues = '[]' WHERE selection_id = 'SEL-1'",
				"UPDATE evaluation_batch_selection SET normal_zero_candidates = NULL WHERE selection_id = 'SEL-1'")) {
			assertThrows(DataAccessException.class, () -> jdbc.sql(statement).update(), statement);
		}
		assertEquals(before, rows("evaluation_batch_selection", "true"));

		// A flag with issues, both flags, or a flag on an unfinished selection never reaches the table.
		begin("SEL-1", "SEL-2", request("SEL-2"), T0.plusHours(1));
		for (String statement : List.of(
				"UPDATE evaluation_batch_selection SET publishable = false, normal_zero_candidates = false, verification_issues = '[]' WHERE selection_id = 'SEL-2'",
				"UPDATE evaluation_batch_selection SET completion = 'FULL' WHERE selection_id = 'SEL-2'",
				"""
				UPDATE evaluation_batch_selection SET status = 'COMPLETED', result = '{}', recorded_at = now(), job_id = 'J',
				    publishable = true, normal_zero_candidates = false, verification_issues = '["x"]' WHERE selection_id = 'SEL-2'
				""",
				"""
				UPDATE evaluation_batch_selection SET status = 'COMPLETED', result = '{}', recorded_at = now(), job_id = 'J',
				    publishable = true, normal_zero_candidates = true, verification_issues = '[]' WHERE selection_id = 'SEL-2'
				""")) {
			assertThrows(DataAccessException.class, () -> jdbc.sql(statement).update(), statement);
		}
	}

	@Test
	void aReportIsIssuedOnceFrozenLookedUpByTokenAndRevokedForGood() {
		pinAcknowledged("A", "SN-A", "EV-A", "JOB-A");
		Map<String, Object> documentA = smallDocument("A", "EV-A", "SN-A", "COMPARABLE");
		store.recordSmallResult("EV-A", new TerminalResult("COMPLETED", documentA, null, T0), null);
		begin(null, "SEL-1", BATCH.selectionRequest("SEL-1",
				List.of(new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED, documentA, null))), T0);
		store.saveSelectionJob(BATCH.batchId(), "SEL-1", "JOB-L1");
		Map<String, Object> result = new LinkedHashMap<>(largeResult("SEL-1", "FULL", "SELECTED",
				List.of(verdict("A", "EV-A", "CANDIDATE")), List.of()));
		result.put("candidates", List.of(Map.of("companyId", "A", "evaluationId", "EV-A", "selectionReason", "근거 [A/E01]")));
		var clients = org.mockito.Mockito.mock(EvaluationClients.class);
		org.mockito.Mockito.when(clients.getSnapshot("SN-A")).thenReturn(Map.of("snapshotId", "SN-A", "sources", List.of()));
		var reports = new ReportStore(jdbc, JsonMapper.builder().build());
		var clock = new java.util.concurrent.atomic.AtomicReference<>(CUTOFF.toInstant());
		var service = new ReportService(store, reports, clients, new ReportTokens(ReportTest.KEY), "https://buffett.example",
				new java.time.Clock() {
					public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
					public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
					public java.time.Instant instant() { return clock.get(); }
				});

		// Recorded but not verified as publishable: no report, also not by direct SQL.
		store.recordSelectionResult(BATCH.batchId(), "SEL-1", new TerminalResult("COMPLETED", result, null, T0.plusHours(1)),
				new SelectionVerification.Verification(false, false, List.of("fixture")));
		assertThrows(IllegalStateException.class, () -> service.issue(BATCH.batchId(), CUTOFF));
		assertTrue(service.publication(BATCH.batchId(), CUTOFF).isEmpty(), "a blocked result is held");
		assertThrows(DataAccessException.class, () -> reports.insert("RPT-x", BATCH.batchId(), "SEL-1", new byte[32],
				Map.of(), T0));

		begin("SEL-1", "SEL-2", BATCH.selectionRequest("SEL-2",
				List.of(new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED, documentA, null))), T0.plusHours(2));
		store.saveSelectionJob(BATCH.batchId(), "SEL-2", "JOB-L2");
		result.put("selectionId", "SEL-2");
		store.recordSelectionResult(BATCH.batchId(), "SEL-2", new TerminalResult("COMPLETED", result, null, T0.plusHours(3)),
				new SelectionVerification.Verification(true, false, List.of()));

		var issued = service.issue(BATCH.batchId(), CUTOFF);
		assertEquals(List.of("SEL-2", BATCH.batchId()), List.of(issued.selectionId(), issued.batchId()));
		assertTrue(issued.reportUrl().startsWith("https://buffett.example/r/"), issued.reportUrl());
		String token = issued.reportUrl().substring("https://buffett.example/r/".length());
		assertEquals(issued, service.issue(BATCH.batchId(), CUTOFF), "issuing again returns the same link");
		// B03-04: the publication carries the same selection and link, and its summary comes from the frozen report.
		var publication = service.publication(BATCH.batchId(), CUTOFF).orElseThrow();
		assertEquals(List.of("SEL-2", "CANDIDATES", issued.reportUrl()),
				List.of(publication.get("selectionId"), publication.get("kind"), publication.get("reportUrl")));
		assertEquals("A", ((Map<?, ?>) ((List<?>) publication.get("candidates")).getFirst()).get("companyId"));
		assertEquals(publication, service.publication(BATCH.batchId(), CUTOFF).orElseThrow());
		assertEquals(1, reports.reports(BATCH.batchId()).size());

		// The token opens the body as issued, with no expiry: years later it is the same.
		var body = service.lookup(token).orElseThrow();
		assertEquals("SEL-2", body.get("selectionId"));
		assertEquals(ReportStore.kst(issued.issuedAt()), body.get("issuedAt"));
		assertTrue(((String) body.get("issuedAt")).endsWith("+09:00"));
		assertEquals("A", ((Map<?, ?>) ((List<?>) body.get("candidates")).getFirst()).get("companyId"));
		clock.set(CUTOFF.plusYears(5).toInstant());
		assertEquals(body, service.lookup(token).orElseThrow());
		assertTrue(service.lookup(token.substring(1) + "A").isEmpty());
		assertTrue(service.lookup(new ReportTokens(ReportTest.KEY).token("RPT-unknown")).isEmpty());

		// The database keeps no token, and the frozen report cannot be rewritten or removed.
		assertEquals(0, jdbc.sql("SELECT count(*) FROM evaluation_report WHERE report::text LIKE :t OR encode(token_hash, 'escape') LIKE :t")
				.param("t", "%" + token + "%").query(Integer.class).single());
		for (String statement : List.of(
				"UPDATE evaluation_report SET report = '{}'",
				"UPDATE evaluation_report SET token_hash = sha256('x')",
				"UPDATE evaluation_report SET issued_at = now()",
				"UPDATE evaluation_report SET revoked_at = now()",
				"DELETE FROM evaluation_report",
				"TRUNCATE evaluation_report")) {
			assertThrows(DataAccessException.class, () -> jdbc.sql(statement).update(), statement);
		}

		// Revoked for good; a new issue makes a different link to the same result.
		assertTrue(service.revoke(issued.reportId(), "링크 유출 의심"));
		assertTrue(service.lookup(token).isEmpty());
		assertTrue(!service.revoke(issued.reportId(), "다시"));
		assertThrows(DataAccessException.class, () -> jdbc.sql(
				"UPDATE evaluation_report SET revoked_at = NULL, revoke_reason = NULL").update());
		var reissued = service.issue(BATCH.batchId(), CUTOFF);
		assertTrue(!reissued.reportUrl().equals(issued.reportUrl()));
		assertTrue(service.lookup(token).isEmpty());
		assertEquals("SEL-2", service.lookup(reissued.reportUrl().substring(reissued.reportUrl().lastIndexOf('/') + 1))
				.orElseThrow().get("selectionId"));
		var history = reports.reports(BATCH.batchId());
		assertEquals(Arrays.asList(issued.reportId(), "링크 유출 의심", reissued.reportId(), null),
				Arrays.asList(history.get(0).reportId(), history.get(0).revokeReason(), history.get(1).reportId(),
						history.get(1).revokeReason()));
	}

	@Test
	void aLargeResultThatDoesNotMatchItsEntriesIsKeptWithoutCompanyOutcomes() {
		pinAcknowledged("A", "SN-A", "EV-A", "JOB-A");
		Map<String, Object> documentA = smallDocument("A", "EV-A", "SN-A", "COMPARABLE");
		store.recordSmallResult("EV-A", new TerminalResult("COMPLETED", documentA, null, T0), null);
		begin(null, "SEL-1", BATCH.selectionRequest("SEL-1", List.of(
				new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED, documentA, null),
				new SelectionEntry("C", null, null, RunStatus.NOT_EVALUATED, null, null))), T0);
		store.saveSelectionJob(BATCH.batchId(), "SEL-1", "JOB-L1");

		Map<String, Object> mismatched = largeResult("SEL-1", "FULL", "SELECTED",
				List.of(verdict("A", "EV-unknown", "CANDIDATE")), List.of(notCompared("C", null, "NOT_EVALUATED")));
		store.recordSelectionResult(BATCH.batchId(), "SEL-1", new TerminalResult("COMPLETED", mismatched, null, T0));

		var selection = store.selectionHistory(BATCH.batchId(), CUTOFF).getFirst();
		assertEquals(List.of("FULL", "SELECTED"), List.of(selection.completion(), selection.batchResult()));
		assertEquals("기업 A의 평가 ID가 선정 요청과 다름", selection.outcomeIssue());
		assertTrue(store.selectionEntries("SEL-1").stream().allMatch(entry -> entry.outcome() == null));
		assertEquals(mismatched, store.selectionResult("SEL-1").orElseThrow().result());
	}

	/** A and B pinned and acknowledged; A completed, B failed, C has no snapshot; SEL-1 recorded with A as candidate. */
	@Test
	void aWeekWithOneFailedSmallAndAFailedLargeEndsWithAPublishableRecordAndKeepsBothFailures() {
		var batch = SmallResultCheckTest.BATCH;
		var window = SmallResultCheckTest.WINDOW;
		var plan = new WeeklyEvaluationPlan(batch, window, LocalDate.parse("2026-12-03"), List.of("005930"));
		Instant cutoff = window.publicationCutoff().toInstant();
		var now = new AtomicReference<>(window.evaluationAt().toInstant());
		Clock clock = mock(Clock.class);
		when(clock.instant()).thenAnswer(call -> now.get());
		var clients = mock(EvaluationClients.class);
		var runner = new WeeklyEvaluationRunner(store, clients, clock, duration -> now.set(now.get().plus(duration)),
				Duration.ofMinutes(1), Duration.ofHours(3), Duration.ofHours(24), Duration.ofMinutes(5));
		Map<String, Object> unavailable = Map.of("status", "FAILED",
				"error", Map.of("code", "LLM_UNAVAILABLE", "message", "fixture"));
		when(clients.getSnapshot(SmallResultCheckTest.SNAPSHOT_ID)).thenReturn(SmallResultCheckTest.snapshot("005930"));
		when(clients.submitSmall(any(), any(), any(), any(), any())).thenReturn("JOB-S1", "JOB-S2");
		when(clients.submitSelection(anyMap())).thenReturn("JOB-L1", "JOB-L2");
		when(clients.getJob("JOB-S1")).thenReturn(unavailable);
		// Running at first, so that the two attempts are recorded at different times.
		when(clients.getJob("JOB-S2")).thenReturn(Map.of("status", "RUNNING")).thenAnswer(call -> Map.of("status", "COMPLETED", "result", SmallResultCheckTest.result(
				"005930", store.smallTarget(batch.batchId(), "005930").evaluationId(), SmallResultCheckTest.SNAPSHOT_ID,
				SmallResultCheckTest.ref("S1", "/sections/coreFinancials/rows/0/borrowings"))));
		when(clients.getJob("JOB-L1")).thenReturn(unavailable);
		when(clients.getJob("JOB-L2")).thenAnswer(call -> {
			var current = store.selectionHistory(batch.batchId(), window.publicationCutoff()).getLast();
			Map<String, Object> result = new LinkedHashMap<>(largeResult(current.selectionId(), "FULL",
					"NO_CANDIDATES_AMONG_COMPARED", List.of(verdict("005930",
							store.smallTarget(batch.batchId(), "005930").evaluationId(), "NOT_APPLICABLE")), List.of()));
			result.putAll(Map.of("meta", batch.selectionRequest(current.selectionId(), List.of(new SelectionEntry("005930",
					null, null, RunStatus.NOT_EVALUATED, null, null))).get("meta"), "publishable", false,
					"normalZeroCandidates", true, "candidates", List.of(), "counts", Map.of("total", 1, "compared", 1,
							"selected", 0, "dataInsufficient", 0, "judgmentDeferred", 0, "minimumConditionFailed", 0,
							"failed", 0, "notEvaluated", 0, "reviewRequired", 0)));
			return Map.of("status", "COMPLETED", "result", result);
		});

		transaction.executeWithoutResult(status -> {
			store.stageWeeklyPlan(plan);
			var submission = new WeeklyEvaluationRunner.SmallSubmission(
					runner.startSmall(batch, "005930", SmallResultCheckTest.SNAPSHOT_ID), null);
			var first = runner.selectAfterSmall(plan, Map.of("005930", submission), cutoff).orElseThrow();
			var failed = runner.recordSelection(plan, first.selectionId(), cutoff).orElseThrow();
			var second = runner.reselectFailed(plan, first, failed, cutoff).orElseThrow();
			runner.recordSelection(plan, second.selectionId(), cutoff).orElseThrow();
		});

		var smalls = store.smallHistory(batch.batchId());
		assertEquals(List.of("FAILED", "COMPLETED"), smalls.stream().map(EvaluationBatchStore.SmallAttempt::status).toList());
		assertEquals(List.of(false, true), smalls.stream().map(EvaluationBatchStore.SmallAttempt::current).toList());
		assertEquals(List.of(SmallResultCheckTest.SNAPSHOT_ID, SmallResultCheckTest.SNAPSHOT_ID),
				smalls.stream().map(EvaluationBatchStore.SmallAttempt::snapshotId).toList());
		var selections = store.selectionHistory(batch.batchId(), window.publicationCutoff());
		assertEquals(List.of("FAILED", "COMPLETED"),
				selections.stream().map(EvaluationBatchStore.SelectionAttempt::status).toList());
		assertEquals(List.of(), selections.getLast().verificationIssues());
		var published = store.currentSelectionRecordedBy(batch.batchId(), window.publicationCutoff()).orElseThrow();
		assertEquals(selections.getLast().selectionId(), published.selectionId());
		assertEquals(Boolean.TRUE, published.normalZeroCandidates());
	}

	private Map<String, Object> recordFirstSelection() {
		pinAcknowledged("A", "SN-A", "EV-A", "JOB-A");
		pinAcknowledged("B", "SN-B", "EV-B", "JOB-B");
		Map<String, Object> documentA = smallDocument("A", "EV-A", "SN-A", "COMPARABLE");
		store.recordSmallResult("EV-A", new TerminalResult("COMPLETED", documentA, null, T0), null);
		store.recordSmallResult("EV-B", failed(T0), null);
		begin(null, "SEL-1", BATCH.selectionRequest("SEL-1", List.of(
				new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED, documentA, null),
				new SelectionEntry("B", "EV-B", "SN-B", RunStatus.FAILED, null, null),
				new SelectionEntry("C", null, null, RunStatus.NOT_EVALUATED, null, null))), T0.plusMinutes(30));
		store.saveSelectionJob(BATCH.batchId(), "SEL-1", "JOB-L1");
		Map<String, Object> result = largeResult("SEL-1", "PARTIAL", "SELECTED", List.of(verdict("A", "EV-A", "CANDIDATE")),
				List.of(notCompared("B", null, "FAILED"), notCompared("C", null, "NOT_EVALUATED")));
		store.recordSelectionResult(BATCH.batchId(), "SEL-1", new TerminalResult("COMPLETED", result, null, T0.plusHours(1)));
		return result;
	}

	private void pinAcknowledged(String companyId, String snapshotId, String evaluationId, String jobId) {
		transaction.executeWithoutResult(status -> store.pinSmall(BATCH.batchId(), companyId, snapshotId, evaluationId));
		store.saveSmallJob(evaluationId, jobId);
	}

	private String rows(String table, String where) {
		return jdbc.sql("SELECT jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)::text) FROM " + table + " t WHERE " + where)
				.query(String.class).single();
	}

	private String everyRecord() {
		return String.join("\n", rows("evaluation_batch", "true"), rows("evaluation_batch_target", "true"),
				rows("evaluation_batch_small_attempt", "true"), rows("evaluation_batch_selection", "true"),
				rows("evaluation_selection_entry", "true"));
	}

	private static Map<String, Object> request(String selectionId) {
		return BATCH.selectionRequest(selectionId, List.of(new SelectionEntry("A", null, null, RunStatus.NOT_EVALUATED, null, null)));
	}

	private static Map<String, Object> smallDocument(String companyId, String evaluationId, String snapshotId, String comparability) {
		return Map.of("meta", META, "companyId", companyId, "evaluationId", evaluationId, "snapshotId", snapshotId,
				"comparability", Map.of("status", comparability, "timeStatus", "VERIFIED", "reason", "fixture"));
	}

	private static Map<String, Object> largeResult(String selectionId, String completion, String batchResult,
			List<Map<String, Object>> verdicts, List<Map<String, Object>> notCompared) {
		return Map.of("meta", META, "selectionId", selectionId, "completion", completion, "batchResult", batchResult,
				"verdicts", verdicts, "notCompared", notCompared, "candidates", List.of());
	}

	private static Map<String, Object> verdict(String companyId, String evaluationId, String verdict) {
		return Map.of("companyId", companyId, "evaluationId", evaluationId, "verdict", verdict, "reason", "fixture");
	}

	private static Map<String, Object> notCompared(String companyId, String evaluationId, String status) {
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("companyId", companyId);
		row.put("evaluationId", evaluationId);
		row.put("status", status);
		row.put("reason", "FAILED".equals(status) ? "Small 실행 실패" : "fixture");
		return row;
	}

	private static List<Object> small(EvaluationBatchStore.SmallAttempt attempt) {
		return Arrays.asList(attempt.companyId(), attempt.evaluationId(), attempt.snapshotId(), attempt.status(),
				attempt.comparabilityStatus(), attempt.timeStatus(), attempt.current());
	}

	private static List<Object> entry(EvaluationBatchStore.SelectionEntryRecord entry) {
		return Arrays.asList(entry.companyId(), entry.evaluationId(), entry.snapshotId(), entry.runStatus(), entry.outcome());
	}

	private static List<Object> selection(EvaluationBatchStore.SelectionAttempt attempt) {
		return Arrays.asList(attempt.selectionId(), attempt.status(), attempt.batchResult(), attempt.current());
	}

	private void begin(String expected, String selectionId, Map<String, Object> request, OffsetDateTime at) {
		transaction.executeWithoutResult(status -> store.beginSelection(BATCH.batchId(), expected, selectionId, request, at));
	}

	private static List<Object> row(EvaluationBatchStore.SelectionAttempt attempt) {
		return List.of(attempt.selectionId(), attempt.current(), attempt.currentAtCutoff(), attempt.recordedByCutoff());
	}

	private static TerminalResult completed(String selectionId, OffsetDateTime at) {
		return new TerminalResult("COMPLETED", Map.of("selectionId", selectionId), null, at);
	}

	private static TerminalResult failed(OffsetDateTime at) {
		return new TerminalResult("FAILED", null, Map.of("code", "LLM_RESULT_LOST", "message", "fixture"), at);
	}

	private static String requiredEnvironment(String key) {
		String value = System.getenv(key);
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(key + " is required for the isolated PostgreSQL tests");
		}
		return value;
	}
}
