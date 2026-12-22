package com.buffetttest.evaluation.run;

import static com.buffetttest.evaluation.store.StoreFixtures.BATCH;
import static com.buffetttest.evaluation.store.StoreFixtures.largeResult;
import static com.buffetttest.evaluation.store.StoreFixtures.verdict;
import com.buffetttest.evaluation.client.ProcessorJob;
import com.buffetttest.evaluation.Fixtures;
import com.buffetttest.evaluation.IsolatedSchema;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.batch.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.client.EvaluationClients;
import com.buffetttest.evaluation.run.WeeklyEvaluationRunner;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.evaluation.store.StoreFixtures;

/** A week with failed Small and Large jobs against an isolated PostgreSQL schema. */
@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class WeeklyEvaluationFailurePostgresTest {

	private IsolatedSchema db;
	private JdbcClient jdbc;
	private TransactionTemplate transaction;
	private EvaluationBatchStore store;

	@BeforeEach
	void migrateIsolatedSchema() {
		db = IsolatedSchema.migrate("b02");
		jdbc = db.jdbc();
		transaction = db.transaction();
		store = new EvaluationBatchStore(jdbc, JsonMapper.builder().build());
		store.register(BATCH, LocalDate.parse("2026-12-18"));
	}

	@AfterEach
	void cleanIsolatedSchema() {
		if (db != null) {
			db.clean();
		}
	}

	/** A and B pinned and acknowledged; A completed, B failed, C has no snapshot; SEL-1 recorded with A as candidate. */
	@Test
	void aWeekWithOneFailedSmallAndAFailedLargeEndsWithAPublishableRecordAndKeepsBothFailures() {
		var batch = Fixtures.BATCH;
		var window = Fixtures.WINDOW;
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
		when(clients.getSnapshot(Fixtures.SNAPSHOT_ID)).thenReturn(Fixtures.snapshot("005930"));
		when(clients.submitSmall(any(), any(), any(), any(), any(), any())).thenReturn("JOB-S1", "JOB-S2");
		when(clients.submitSelection(anyMap())).thenReturn("JOB-L1", "JOB-L2");
		when(clients.getJob("JOB-S1")).thenReturn(ProcessorJob.of(unavailable));
		// Running at first, so that the two attempts are recorded at different times.
		when(clients.getJob("JOB-S2")).thenReturn(ProcessorJob.of(Map.of("status", "RUNNING"))).thenAnswer(call -> ProcessorJob.of(Map.of("status", "COMPLETED", "result", Fixtures.result(
				"005930", store.smallTarget(batch.batchId(), "005930").evaluationId(), Fixtures.SNAPSHOT_ID,
				Fixtures.ref("S1", "/sections/coreFinancials/rows/0/borrowings")))));
		when(clients.getJob("JOB-L1")).thenReturn(ProcessorJob.of(unavailable));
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
			return ProcessorJob.of(Map.of("status", "COMPLETED", "result", result));
		});

		transaction.executeWithoutResult(status -> {
			store.stageWeeklyPlan(plan);
			var submission = new WeeklyEvaluationRunner.SmallSubmission(
					runner.startSmall(batch, "005930", Fixtures.SNAPSHOT_ID), null);
			var first = runner.selectAfterSmall(plan, Map.of("005930", submission), cutoff).orElseThrow();
			var failed = runner.recordSelection(plan, first.selectionId(), cutoff).orElseThrow();
			var second = runner.reselectFailed(plan, first, failed, cutoff).orElseThrow();
			runner.recordSelection(plan, second.selectionId(), cutoff).orElseThrow();
		});

		var smalls = store.smallHistory(batch.batchId());
		assertEquals(List.of("FAILED", "COMPLETED"), smalls.stream().map(EvaluationBatchStore.SmallAttempt::status).toList());
		assertEquals(List.of(false, true), smalls.stream().map(EvaluationBatchStore.SmallAttempt::current).toList());
		assertEquals(List.of(Fixtures.SNAPSHOT_ID, Fixtures.SNAPSHOT_ID),
				smalls.stream().map(EvaluationBatchStore.SmallAttempt::snapshotId).toList());
		var selections = store.selectionHistory(batch.batchId(), window.publicationCutoff());
		assertEquals(List.of("FAILED", "COMPLETED"),
				selections.stream().map(EvaluationBatchStore.SelectionAttempt::status).toList());
		assertEquals(List.of(), selections.getLast().verificationIssues());
		var published = store.currentSelectionRecordedBy(batch.batchId(), window.publicationCutoff()).orElseThrow();
		assertEquals(selections.getLast().selectionId(), published.selectionId());
		assertEquals(Boolean.TRUE, published.normalZeroCandidates());
	}

	private void begin(String expected, String selectionId, Map<String, Object> request, OffsetDateTime at) {
		StoreFixtures.begin(store, transaction, expected, selectionId, request, at);
	}

	private void pinAcknowledged(String companyId, String snapshotId, String evaluationId, String jobId) {
		StoreFixtures.pinAcknowledged(store, transaction, companyId, snapshotId, evaluationId, jobId);
	}
}
