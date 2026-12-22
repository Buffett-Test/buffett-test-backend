package com.buffetttest.evaluation.run;

import static com.buffetttest.evaluation.Fixtures.BATCH;
import static com.buffetttest.evaluation.Fixtures.SNAPSHOT_ID;
import static com.buffetttest.evaluation.Fixtures.WINDOW;
import static com.buffetttest.evaluation.Fixtures.ref;
import static com.buffetttest.evaluation.Fixtures.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import com.buffetttest.evaluation.client.ProcessorJob;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.client.EvaluationClients;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.verification.SelectionVerification;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SmallTarget;
import com.buffetttest.evaluation.store.EvaluationBatchStore.TerminalResult;
import com.buffetttest.evaluation.run.WeeklyEvaluationRunner.SmallSubmission;
import com.buffetttest.evaluation.Fixtures;


/** B02-04: pinned snapshot, new evaluation/selection IDs, internal record of earlier and late results. */
class WeeklyEvaluationHistoryTest {

	private static final String SAMSUNG = "005930";
	/** Trading day of the real W49 snapshots: captured on 12/03 under the Thursday rule, before decision record §36 moved it to Friday. Earlier than the requested Friday, as after a holiday. */
	private static final LocalDate PRICE_DATE = LocalDate.parse("2026-12-03");
	private static final String ROW = "/sections/coreFinancials/rows/0";
	private static final Instant CUTOFF = WINDOW.publicationCutoff().toInstant();
	private static final Map<String, Object> FAILED = Map.of("jobId", "JOB-old", "status", "FAILED",
			"error", Map.of("code", "LLM_RESULT_LOST", "message", "fixture"));

	private final EvaluationBatchStore store = mock(EvaluationBatchStore.class);
	private final EvaluationClients clients = mock(EvaluationClients.class);
	private final AtomicReference<Instant> now = new AtomicReference<>(WINDOW.evaluationAt().toInstant());
	private final WeeklyEvaluationRunner runner = new WeeklyEvaluationRunner(store, clients, new MovingClock(),
			duration -> now.set(now.get().plus(duration)), Duration.ofMinutes(10), Duration.ofHours(3), Duration.ofHours(24));

	{
		when(store.requireInputs(BATCH)).thenReturn(PRICE_DATE);
		when(clients.getSnapshot(SNAPSHOT_ID)).thenReturn(Fixtures.snapshot(SAMSUNG));
		when(clients.submitSelection(anyMap())).thenReturn("JOB-large-new");
	}

	@Test
	void collectionRecordsEveryFinishedSmallWithItsReviewReasonButNotUnfinishedOnes() {
		when(store.smallTarget("2026-W49", SAMSUNG)).thenReturn(new SmallTarget(SNAPSHOT_ID, "EV-S", "JOB-S"));
		when(store.smallTarget("2026-W49", "B")).thenReturn(new SmallTarget("SN-B", "EV-B", "JOB-B"));
		when(store.smallTarget("2026-W49", "C")).thenReturn(new SmallTarget("SN-C", "EV-C", "JOB-C"));
		var wrongSnapshot = result(SAMSUNG, "EV-S", "SN-other", ref("S1", ROW + "/borrowings"));
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(Map.of("jobId", "JOB-S", "status", "COMPLETED", "result", wrongSnapshot)));
		when(clients.getJob("JOB-B")).thenReturn(ProcessorJob.of(Map.of("jobId", "JOB-B", "status", "FAILED",
				"error", Map.of("code", "LLM_UNAVAILABLE", "message", "fixture"))));
		when(clients.getJob("JOB-C")).thenReturn(ProcessorJob.of(Map.of("jobId", "JOB-C", "status", "RUNNING")));

		runner.collectSmallResults(BATCH, List.of(SAMSUNG, "B", "C"), Map.of(SAMSUNG, new SmallSubmission("JOB-S", null),
				"B", new SmallSubmission("JOB-B", null), "C", new SmallSubmission("JOB-C", null)), now.get());

		var completed = ArgumentCaptor.forClass(TerminalResult.class);
		verify(store).recordSmallResult(eq("EV-S"), completed.capture(), eq("Small 응답의 스냅샷 ID가 배치에 고정된 스냅샷과 다름"));
		assertEquals("COMPLETED", completed.getValue().status());
		assertEquals(wrongSnapshot, completed.getValue().result());
		assertEquals(now.get(), completed.getValue().recordedAt().toInstant());
		var failed = ArgumentCaptor.forClass(TerminalResult.class);
		verify(store).recordSmallResult(eq("EV-B"), failed.capture(), eq(null));
		assertEquals("LLM_UNAVAILABLE", failed.getValue().error().get("code"));
		verify(store, never()).recordSmallResult(eq("EV-C"), any(), any());
	}

	@Test
	void recoveryRecordsTheFailedAttemptThenUsesANewIdOnThePinnedSnapshot() {
		when(store.smallTarget("2026-W49", SAMSUNG)).thenReturn(new SmallTarget(SNAPSHOT_ID, "EV-old", "JOB-old"));
		when(clients.getJob("JOB-old")).thenReturn(ProcessorJob.of(FAILED));
		when(clients.submitSmall(eq(BATCH), eq(SAMSUNG), anyString(), eq(SNAPSHOT_ID), anyMap(), any())).thenReturn("JOB-new");

		assertEquals("JOB-new", runner.recoverSmall(BATCH, SAMSUNG, "EV-old"));

		var newId = ArgumentCaptor.forClass(String.class);
		var calls = inOrder(store, clients);
		calls.verify(clients).getJob("JOB-old");
		calls.verify(store).recordSmallResult(eq("EV-old"), any(TerminalResult.class), eq(null));
		calls.verify(store).replaceSmallEvaluation(eq("2026-W49"), eq(SAMSUNG), eq("EV-old"), newId.capture());
		calls.verify(clients).submitSmall(eq(BATCH), eq(SAMSUNG), eq(newId.getValue()), eq(SNAPSHOT_ID), anyMap(), any());
		assertNotEquals("EV-old", newId.getValue());
	}

	@Test
	void reselectionUsesThePlanTheCurrentAttemptsAndANewSelectionIdAfterTheExpectedOne() {
		when(store.planCompanies("2026-W49")).thenReturn(List.of(SAMSUNG, "A"));
		Map<String, SmallTarget> targets = new LinkedHashMap<>();
		targets.put(SAMSUNG, new SmallTarget(SNAPSHOT_ID, "EV-recovered", "JOB-recovered"));
		when(store.smallTargets("2026-W49")).thenReturn(targets);
		when(store.smallTarget("2026-W49", SAMSUNG)).thenReturn(targets.get(SAMSUNG));
		when(clients.getJob("JOB-recovered")).thenReturn(ProcessorJob.of(Map.of("jobId", "JOB-recovered", "status", "COMPLETED",
				"result", result(SAMSUNG, "EV-recovered", SNAPSHOT_ID, ref("S1", ROW + "/borrowings")))));

		var start = runner.reselect(BATCH, "SEL-first").orElseThrow();

		assertNotEquals("SEL-first", start.selectionId());
		assertEquals("JOB-large-new", start.jobId());
		assertEquals(RunStatus.COMPLETED, start.entries().get(0).runStatus());
		assertEquals("EV-recovered", start.entries().get(0).expectedEvaluationId());
		assertEquals(SNAPSHOT_ID, start.entries().get(0).expectedSnapshotId());
		assertEquals(RunStatus.NOT_EVALUATED, start.entries().get(1).runStatus());
		verify(store).beginSelection(eq("2026-W49"), eq("SEL-first"), eq(start.selectionId()), anyMap(), any());
	}

	@Test
	void aLargeResultStoredAfterTheCutoffIsRecordedWithItsTime() {
		when(store.acknowledgedSelectionJob("2026-W49", "SEL-1")).thenReturn(Optional.of("JOB-L"));
		// One company, not compared: Large's own counts and flags are checked before the result is stored.
		when(store.selectionRequest("SEL-1")).thenReturn(BATCH.selectionRequest("SEL-1",
				List.of(new EvaluationBatch.SelectionEntry(SAMSUNG, null, null, RunStatus.NOT_EVALUATED, null, null))));
		var large = Map.<String, Object>of("selectionId", "SEL-1", "meta", meta(), "completion", "PARTIAL",
				"batchResult", "NO_COMPARABLE", "publishable", false, "normalZeroCandidates", false,
				"counts", Map.of("total", 1, "compared", 0, "selected", 0, "dataInsufficient", 0, "judgmentDeferred", 0,
						"minimumConditionFailed", 0, "failed", 0, "notEvaluated", 1, "reviewRequired", 0),
				"candidates", List.of(), "verdicts", List.of(),
				"notCompared", List.of(Map.of("companyId", SAMSUNG, "status", "NOT_EVALUATED", "reason", "fixture")));
		// Finishes only after Monday 09:00 KST.
		when(clients.getJob("JOB-L")).thenAnswer(call -> ProcessorJob.of(now.get().isAfter(CUTOFF)
				? Map.of("jobId", "JOB-L", "status", "COMPLETED", "result", large)
				: Map.of("jobId", "JOB-L", "status", "RUNNING")));

		var recorded = runner.recordSelection(plan(), "SEL-1").orElseThrow();

		assertTrue(recorded.recordedAt().toInstant().isAfter(CUTOFF));
		verify(store).recordSelectionResult("2026-W49", "SEL-1", recorded,
				new SelectionVerification.Verification(false, false, List.of()));
	}

	@Test
	void aLargeJobUnfinishedWhenTheWindowClosesIsNotRecorded() {
		when(store.acknowledgedSelectionJob("2026-W49", "SEL-1")).thenReturn(Optional.of("JOB-L"));
		when(clients.getJob("JOB-L")).thenReturn(ProcessorJob.of(Map.of("jobId", "JOB-L", "status", "RUNNING")));

		assertTrue(runner.recordSelection(plan(), "SEL-1").isEmpty());

		assertTrue(!now.get().isBefore(CUTOFF.plus(Duration.ofHours(24))));
		verify(store, never()).recordSelectionResult(anyString(), anyString(), any(), any());
	}

	@Test
	void anOperatorRunWaitsForTheLargeJobUntilItsOwnCutoffPlusTheWindow() {
		when(store.acknowledgedSelectionJob("2026-W49", "SEL-1")).thenReturn(Optional.of("JOB-L"));
		when(clients.getJob("JOB-L")).thenReturn(ProcessorJob.of(Map.of("jobId", "JOB-L", "status", "RUNNING")));
		Instant operatorCutoff = CUTOFF.plus(Duration.ofDays(10));

		assertTrue(runner.recordSelection(plan(), "SEL-1", operatorCutoff).isEmpty());

		assertTrue(!now.get().isBefore(operatorCutoff.plus(Duration.ofHours(24))));
	}

	@Test
	void aLargeResultForAnotherSelectionIsNotRecorded() {
		when(store.acknowledgedSelectionJob("2026-W49", "SEL-1")).thenReturn(Optional.of("JOB-L"));
		when(clients.getJob("JOB-L")).thenReturn(ProcessorJob.of(Map.of("jobId", "JOB-L", "status", "COMPLETED",
				"result", Map.of("selectionId", "SEL-other", "meta", meta()))));

		assertThrows(IllegalStateException.class, () -> runner.recordSelection(plan(), "SEL-1"));

		verify(store, never()).recordSelectionResult(anyString(), anyString(), any(), any());
	}

	@Test
	void anUnacknowledgedSelectionHasNothingToRecord() {
		when(store.acknowledgedSelectionJob("2026-W49", "SEL-1")).thenReturn(Optional.empty());

		assertThrows(IllegalStateException.class, () -> runner.recordSelection(plan(), "SEL-1"));
		verify(clients, never()).getJob(anyString());
	}

	@Test
	void terminalResultsNeedTheirPayload() {
		var at = WINDOW.publicationCutoff();
		assertThrows(IllegalArgumentException.class, () -> new TerminalResult("FAILED", null, null, at));
		assertThrows(IllegalArgumentException.class, () -> new TerminalResult("COMPLETED", null, null, at));
		assertThrows(IllegalArgumentException.class, () -> new TerminalResult("RUNNING", Map.of(), null, at));
		assertNull(new TerminalResult("FAILED", null, Map.of("code", "X"), at).result());
	}

	private static WeeklyEvaluationPlan plan() {
		return new WeeklyEvaluationPlan(BATCH, WINDOW, PRICE_DATE, List.of(SAMSUNG));
	}

	private static Map<String, Object> meta() {
		return Map.of("contractVersion", 2, "batchId", "2026-W49", "asOf", "2026-12-05T09:00:00+09:00",
				"variant", "D0", "timeMode", "STRICT");
	}

	private final class MovingClock extends Clock {
		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now.get();
		}
	}
}
