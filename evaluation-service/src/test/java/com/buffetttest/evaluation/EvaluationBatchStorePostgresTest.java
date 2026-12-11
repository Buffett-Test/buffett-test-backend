package com.buffetttest.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import com.buffetttest.evaluation.EvaluationBatchStore.SmallTarget;
import com.buffetttest.evaluation.EvaluationBatchStore.TerminalResult;

@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class EvaluationBatchStorePostgresTest {

	private static final EvaluationBatch BATCH = new EvaluationBatch("2026-W51",
			OffsetDateTime.parse("2026-12-19T09:00:00+09:00"), List.of());

	private static final OffsetDateTime T0 = OffsetDateTime.parse("2026-12-20T12:00:00+09:00");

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
		store.register(BATCH, LocalDate.parse("2026-12-17"));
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
		WeeklyEvaluationPlan plan = new WeeklyEvaluationPlan(BATCH, window, LocalDate.parse("2026-12-17"), List.of("B", "A"));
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
	void weeklyPlanHasOneClaimEvenWhenTwoSchedulersReachTheSameSunday() throws Exception {
		WeeklyEvaluationWindow window = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
		WeeklyEvaluationPlan plan = new WeeklyEvaluationPlan(BATCH, window, window.requestedPriceDate(), List.of("A", "B"));
		transaction.executeWithoutResult(status -> store.stageWeeklyPlan(plan));
		transaction.executeWithoutResult(status -> store.stageWeeklyPlan(plan));
		assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status ->
				store.stageWeeklyPlan(new WeeklyEvaluationPlan(BATCH, window, window.requestedPriceDate(), List.of("B")))));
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
		Map<String, Object> request = Map.of("selectionId", "SEL-current");
		transaction.executeWithoutResult(status -> store.beginSelection(BATCH.batchId(), null, "SEL-current", request, T0));
		store.saveSelectionJob(BATCH.batchId(), "SEL-current", "JOB-current");
		transaction.executeWithoutResult(status -> store.beginSelection(BATCH.batchId(), null, "SEL-current", request, T0));
		assertEquals("JOB-current", store.selectionJobId(BATCH.batchId(), "SEL-current"));
		assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(
				status -> store.beginSelection(BATCH.batchId(), null, "SEL-current", Map.of("other", true), T0)));
		assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(
				status -> store.beginSelection(BATCH.batchId(), null, "SEL-outdated", Map.of(), T0)));
		assertEquals(1, jdbc.sql("SELECT count(*) FROM evaluation_batch_selection").query(Integer.class).single());

		transaction.executeWithoutResult(
				status -> store.beginSelection(BATCH.batchId(), "SEL-current", "SEL-next", Map.of("selectionId", "SEL-next"), T0.plusMinutes(1)));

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
		Map<String, Object> request = Map.of("selectionId", "SEL-1", "entries", List.of(Map.of("companyId", "A")));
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
		begin("SEL-1", "SEL-2", Map.of("selectionId", "SEL-2"), CUTOFF.plusHours(2));
		store.saveSelectionJob(BATCH.batchId(), "SEL-2", "JOB-L2");
		store.recordSelectionResult(BATCH.batchId(), "SEL-2", completed("SEL-2", CUTOFF.plusHours(3)));

		assertEquals("SEL-1", store.currentSelectionRecordedBy(BATCH.batchId(), CUTOFF).orElseThrow().selectionId());
		var history = store.selectionHistory(BATCH.batchId(), CUTOFF);
		assertEquals(List.of("SEL-1", false, true, true), row(history.get(0)));
		assertEquals(List.of("SEL-2", true, false, false), row(history.get(1)));
	}

	@Test
	void aLateResultOfASupersededSelectionIsRecordedButNeverCounts() {
		begin(null, "SEL-1", Map.of("selectionId", "SEL-1"), T0);
		store.saveSelectionJob(BATCH.batchId(), "SEL-1", "JOB-L1");
		begin("SEL-1", "SEL-2", Map.of("selectionId", "SEL-2"), T0.plusHours(1));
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
