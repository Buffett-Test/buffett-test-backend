package com.buffetttest.evaluation.run;

import static com.buffetttest.evaluation.Fixtures.BATCH;
import static com.buffetttest.evaluation.Fixtures.SNAPSHOT_ID;
import static com.buffetttest.evaluation.Fixtures.WINDOW;
import static com.buffetttest.evaluation.Fixtures.ref;
import static com.buffetttest.evaluation.Fixtures.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.evaluation.client.ProcessorJob;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.client.EvaluationClients;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SmallTarget;
import com.buffetttest.evaluation.run.WeeklyEvaluationRunner.SmallSubmission;
import com.buffetttest.evaluation.Fixtures;


/** B02-03: snapshot → parallel Small → Large selection request. */
class WeeklyEvaluationSelectionTest {

	private static final String SAMSUNG = "005930";
	/** Trading day of the real W49 snapshots: captured on 12/03 under the Thursday rule, before decision record §36 moved it to Friday. Earlier than the requested Friday, as after a holiday. */
	private static final LocalDate PRICE_DATE = LocalDate.parse("2026-12-03");
	private static final String KB ="105560";
	private static final String KB_SNAPSHOT = "SN-546d6a2cec0e7e0f";
	private static final String ROW = "/sections/coreFinancials/rows/0";
	private static final Instant SUNDAY_NINE = WINDOW.evaluationAt().toInstant();
	private static final Instant DEADLINE = WINDOW.publicationCutoff().toInstant().minus(Duration.ofHours(3));

	private final EvaluationBatchStore store = mock(EvaluationBatchStore.class);
	private final EvaluationClients clients = mock(EvaluationClients.class);
	private final AtomicReference<Instant> now = new AtomicReference<>(SUNDAY_NINE);
	private final List<Duration> sleeps = new ArrayList<>();
	private final WeeklyEvaluationRunner runner = new WeeklyEvaluationRunner(store, clients, new MovingClock(),
			duration -> {
				sleeps.add(duration);
				now.set(now.get().plus(duration));
			}, Duration.ofMinutes(1), Duration.ofHours(3));

	{
		when(store.requireInputs(BATCH)).thenReturn(PRICE_DATE);
		when(clients.getSnapshot(SNAPSHOT_ID)).thenReturn(Fixtures.snapshot(SAMSUNG));
		when(clients.getSnapshot(KB_SNAPSHOT)).thenReturn(Fixtures.snapshot(KB));
		when(clients.submitSelection(anyMap())).thenReturn("JOB-large");
	}

	@Test
	void normalRunWaitsForEverySmallJobAndSubmitsVerifiedDocuments() {
		target(SAMSUNG, SNAPSHOT_ID, "EV-S", "JOB-S");
		target(KB, KB_SNAPSHOT, "EV-K", "JOB-K");
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(job("JOB-S", "RUNNING", null)))
				.thenReturn(ProcessorJob.of(job("JOB-S", "COMPLETED", valid(SAMSUNG, "EV-S", SNAPSHOT_ID))));
		when(clients.getJob("JOB-K")).thenReturn(ProcessorJob.of(job("JOB-K", "COMPLETED", valid(KB, "EV-K", KB_SNAPSHOT))));

		var start = runner.selectAfterSmall(plan(SAMSUNG, KB), submissions(SAMSUNG, "JOB-S", KB, "JOB-K")).orElseThrow();

		assertEquals("JOB-large", start.jobId());
		assertTrue(start.selectionId().startsWith("SEL-"));
		assertEquals(List.of(Duration.ofMinutes(1)), sleeps);
		JsonNode request = submittedLarge();
		assertEquals(start.selectionId(), request.path("selectionId").asString());
		assertEquals("2026-W49", request.path("meta").path("batchId").asString());
		JsonNode rows = request.path("entries");
		assertEquals(2, rows.size());
		assertEntry(rows.get(0), SAMSUNG, "EV-S", SNAPSHOT_ID, "COMPLETED");
		assertEquals("EV-S", rows.get(0).path("evaluation").path("evaluationId").asString());
		assertTrue(rows.get(0).path("reviewReason").isMissingNode());
		assertEntry(rows.get(1), KB, "EV-K", KB_SNAPSHOT, "COMPLETED");
		var calls = inOrder(store, clients);
		calls.verify(store).beginSelection(eq("2026-W49"), eq(null), eq(start.selectionId()), anyMap(), any());
		calls.verify(clients).submitSelection(anyMap());
		calls.verify(store).saveSelectionJob("2026-W49", start.selectionId(), "JOB-large");
	}

	@Test
	void partialFailuresKeepTheirOwnStatusInPlanOrder() {
		// A: snapshot failed. B: submission unacknowledged. C: Small FAILED. D: still running at the deadline.
		// E: unreadable until the deadline. F: completed.
		List<String> companies = List.of("A", "B", "C", "D", "E", SAMSUNG);
		target("C", "SN-C", "EV-C", "JOB-C");
		target("D", "SN-D", "EV-D", "JOB-D");
		target("E", "SN-E", "EV-E", "JOB-E");
		target(SAMSUNG, SNAPSHOT_ID, "EV-S", "JOB-S");
		when(clients.getJob("JOB-C")).thenReturn(ProcessorJob.of(job("JOB-C", "FAILED", null)));
		when(clients.getJob("JOB-D")).thenReturn(ProcessorJob.of(job("JOB-D", "RUNNING", null)));
		when(clients.getJob("JOB-E")).thenThrow(new IllegalStateException("connection reset"));
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(job("JOB-S", "COMPLETED", valid(SAMSUNG, "EV-S", SNAPSHOT_ID))));
		Map<String, SmallSubmission> submissions = Map.of("B", new SmallSubmission(null, "ResourceAccessException"),
				"C", new SmallSubmission("JOB-C", null), "D", new SmallSubmission("JOB-D", null),
				"E", new SmallSubmission("JOB-E", null), SAMSUNG, new SmallSubmission("JOB-S", null));

		runner.selectAfterSmall(plan(companies.toArray(String[]::new)), submissions).orElseThrow();

		assertTrue(!now.get().isBefore(DEADLINE), "polls until the collection deadline");
		assertEquals(Duration.ofMinutes(1), sleeps.getFirst());
		JsonNode rows = submittedLarge().path("entries");
		assertEquals(6, rows.size());
		assertEntry(rows.get(0), "A", null, null, "NOT_EVALUATED");
		assertEntry(rows.get(1), "B", null, null, "NOT_EVALUATED");
		assertEntry(rows.get(2), "C", "EV-C", "SN-C", "FAILED");
		assertEntry(rows.get(3), "D", "EV-D", "SN-D", "NOT_EVALUATED");
		assertEntry(rows.get(4), "E", "EV-E", "SN-E", "NOT_EVALUATED");
		assertEntry(rows.get(5), SAMSUNG, "EV-S", SNAPSHOT_ID, "COMPLETED");
		for (int i = 0; i < 5; i++) {
			assertTrue(rows.get(i).path("evaluation").isNull());
			assertTrue(rows.get(i).path("reviewReason").isMissingNode());
		}
		verify(store, never()).smallTarget("2026-W49", "A");
		verify(store, never()).smallTarget("2026-W49", "B");
	}

	@Test
	void aResultForAnotherSnapshotIsSentAsReviewWithoutItsDocument() {
		target(SAMSUNG, SNAPSHOT_ID, "EV-S", "JOB-S");
		target(KB, KB_SNAPSHOT, "EV-K", "JOB-K");
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(job("JOB-S", "COMPLETED", valid(SAMSUNG, "EV-S", "SN-0000000000000000"))));
		// The cited path exists, but fieldSources maps it to S1, not S7.
		when(clients.getJob("JOB-K")).thenReturn(ProcessorJob.of(job("JOB-K", "COMPLETED",
				result(KB, "EV-K", KB_SNAPSHOT, ref("S7", ROW + "/totalEquity")))));

		var start = runner.selectAfterSmall(plan(SAMSUNG, KB), submissions(SAMSUNG, "JOB-S", KB, "JOB-K")).orElseThrow();

		JsonNode rows = submittedLarge().path("entries");
		assertEntry(rows.get(0), SAMSUNG, "EV-S", SNAPSHOT_ID, "COMPLETED");
		assertTrue(rows.get(0).path("evaluation").isNull());
		assertEquals("Small 응답의 스냅샷 ID가 배치에 고정된 스냅샷과 다름", rows.get(0).path("reviewReason").asString());
		assertTrue(rows.get(1).path("evaluation").isNull());
		assertEquals("근거 E01가 스냅샷의 출처와 필드로 연결되지 않음", rows.get(1).path("reviewReason").asString());
		assertNull(start.entries().get(0).evaluation());
	}

	@Test
	void anUnreadablePinnedSnapshotIsSentAsReview() {
		target(KB, "SN-missing", "EV-K", "JOB-K");
		when(clients.getSnapshot("SN-missing")).thenThrow(new IllegalStateException("snapshot not found"));
		when(clients.getJob("JOB-K")).thenReturn(ProcessorJob.of(job("JOB-K", "COMPLETED", valid(KB, "EV-K", "SN-missing"))));

		runner.selectAfterSmall(plan(KB), submissions(KB, "JOB-K")).orElseThrow();

		JsonNode row = submittedLarge().path("entries").get(0);
		assertEquals("COMPLETED", row.path("runStatus").asString());
		assertEquals("검증에 쓸 고정 스냅샷을 조회하지 못함", row.path("reviewReason").asString());
	}

	@Test
	void doesNotRequestLargeWhenNoSmallCompleted() {
		target("C", "SN-C", "EV-C", "JOB-C");
		when(clients.getJob("JOB-C")).thenReturn(ProcessorJob.of(job("JOB-C", "FAILED", null)));

		assertTrue(runner.selectAfterSmall(plan("A", "C"), submissions("C", "JOB-C")).isEmpty());

		verify(store, never()).beginSelection(anyString(), any(), anyString(), anyMap(), any());
		verify(clients, never()).submitSelection(anyMap());
	}

	@Test
	void aSmallAttemptReplacedDuringCollectionStopsTheSelection() {
		when(store.smallTarget("2026-W49", KB)).thenReturn(new SmallTarget(KB_SNAPSHOT, "EV-K-new", "JOB-K-new"));
		when(clients.getJob("JOB-K")).thenReturn(ProcessorJob.of(job("JOB-K", "COMPLETED", valid(KB, "EV-K", KB_SNAPSHOT))));

		assertThrows(IllegalStateException.class, () -> runner.selectAfterSmall(plan(KB), submissions(KB, "JOB-K")));

		verify(clients, never()).submitSelection(anyMap());
	}

	private void target(String companyId, String snapshotId, String evaluationId, String jobId) {
		when(store.smallTarget("2026-W49", companyId)).thenReturn(new SmallTarget(snapshotId, evaluationId, jobId));
	}

	private static Map<String, Object> valid(String companyId, String evaluationId, String snapshotId) {
		return result(companyId, evaluationId, snapshotId, ref("S1", ROW + "/borrowings"), ref("S1", ROW + "/totalEquity"));
	}

	private static Map<String, Object> job(String jobId, String status, Map<String, Object> result) {
		if ("FAILED".equals(status)) {
			return Map.of("jobId", jobId, "status", status, "error", Map.of("code", "LLM_UNAVAILABLE", "message", "fixture"));
		}
		return result == null ? Map.of("jobId", jobId, "status", status)
				: Map.of("jobId", jobId, "status", status, "result", result);
	}

	private static WeeklyEvaluationPlan plan(String... companies) {
		return new WeeklyEvaluationPlan(BATCH, WINDOW, PRICE_DATE, List.of(companies));
	}

	private static Map<String, SmallSubmission> submissions(String... companyAndJob) {
		var map = new java.util.HashMap<String, SmallSubmission>();
		for (int i = 0; i < companyAndJob.length; i += 2) {
			map.put(companyAndJob[i], new SmallSubmission(companyAndJob[i + 1], null));
		}
		return map;
	}

	@SuppressWarnings("unchecked")
	private JsonNode submittedLarge() {
		ArgumentCaptor<Map<String, Object>> request = ArgumentCaptor.forClass(Map.class);
		verify(clients).submitSelection(request.capture());
		return JsonMapper.builder().build().valueToTree(request.getValue());
	}

	private static void assertEntry(JsonNode row, String companyId, String evaluationId, String snapshotId, String status) {
		assertEquals(companyId, row.path("companyId").asString());
		assertEquals(evaluationId, row.path("expectedEvaluationId").isNull() ? null : row.path("expectedEvaluationId").asString());
		assertEquals(snapshotId, row.path("expectedSnapshotId").isNull() ? null : row.path("expectedSnapshotId").asString());
		assertEquals(status, row.path("runStatus").asString());
	}

	private final class MovingClock extends Clock {
		@Override
		public java.time.ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now.get();
		}
	}
}
