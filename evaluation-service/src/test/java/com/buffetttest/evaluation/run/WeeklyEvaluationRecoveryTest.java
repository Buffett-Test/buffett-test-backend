package com.buffetttest.evaluation.run;

import static com.buffetttest.evaluation.Fixtures.BATCH;
import static com.buffetttest.evaluation.Fixtures.SNAPSHOT_ID;
import static com.buffetttest.evaluation.Fixtures.WINDOW;
import static com.buffetttest.evaluation.Fixtures.ref;
import static com.buffetttest.evaluation.Fixtures.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.buffetttest.evaluation.client.ProcessorJob;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.client.EvaluationClients;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.batch.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SmallTarget;
import com.buffetttest.evaluation.store.EvaluationBatchStore.TerminalResult;
import com.buffetttest.evaluation.run.WeeklyEvaluationRunner.SelectionStart;
import com.buffetttest.evaluation.run.WeeklyEvaluationRunner.SmallSubmission;
import com.buffetttest.evaluation.Fixtures;


/** One automatic retry of a failed Small or Large job, so that one failure does not hold back the whole week. */
class WeeklyEvaluationRecoveryTest {

	private static final String SAMSUNG = "005930";
	private static final String KB = "105560";
	private static final String KB_SNAPSHOT = "SN-546d6a2cec0e7e0f";
	private static final LocalDate PRICE_DATE = LocalDate.parse("2026-12-03");
	private static final String ROW = "/sections/coreFinancials/rows/0";
	private static final Instant START = WINDOW.evaluationAt().toInstant();
	private static final Instant CUTOFF = WINDOW.publicationCutoff().toInstant();

	private final EvaluationBatchStore store = mock(EvaluationBatchStore.class);
	private final EvaluationClients clients = mock(EvaluationClients.class);
	private final AtomicReference<Instant> now = new AtomicReference<>(START);
	private final Map<String, SmallTarget> targets = new HashMap<>();
	private final WeeklyEvaluationRunner runner = new WeeklyEvaluationRunner(store, clients, new MovingClock(),
			duration -> now.set(now.get().plus(duration)), Duration.ofMinutes(1), Duration.ofHours(3), Duration.ofHours(24),
			Duration.ofMinutes(5));

	{
		when(store.requireInputs(BATCH)).thenReturn(PRICE_DATE);
		when(clients.getSnapshot(SNAPSHOT_ID)).thenReturn(Fixtures.snapshot(SAMSUNG));
		when(clients.getSnapshot(KB_SNAPSHOT)).thenReturn(Fixtures.snapshot(KB));
		when(clients.submitSelection(anyMap())).thenReturn("JOB-large");
		when(store.smallTarget(eq(BATCH.batchId()), anyString())).thenAnswer(call -> targets.get(call.<String>getArgument(1)));
		doAnswer(call -> targets.computeIfPresent(call.getArgument(1),
				(company, target) -> new SmallTarget(target.snapshotId(), call.getArgument(3), null)))
				.when(store).replaceSmallEvaluation(anyString(), anyString(), anyString(), anyString());
		doAnswer(call -> {
			targets.replaceAll((company, target) -> target.evaluationId().equals(call.getArgument(0))
					? new SmallTarget(target.snapshotId(), target.evaluationId(), call.getArgument(1)) : target);
			return null;
		}).when(store).saveSmallJob(anyString(), anyString());
		targets.put(SAMSUNG, new SmallTarget(SNAPSHOT_ID, "EV-S", "JOB-S"));
		targets.put(KB, new SmallTarget(KB_SNAPSHOT, "EV-K", "JOB-K"));
		when(clients.getJob("JOB-K")).thenReturn(ProcessorJob.of(completed("JOB-K", KB, "EV-K", KB_SNAPSHOT)));
	}

	@ParameterizedTest
	@ValueSource(strings = {"LLM_UNAVAILABLE", "OUTPUT_INVALID", "VERIFICATION_FAILED", "LLM_RESULT_LOST"})
	void aFailedSmallIsEvaluatedAgainOnItsSnapshotBeforeLarge(String code) {
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(failed("JOB-S", code)));
		AtomicReference<Instant> resubmittedAt = new AtomicReference<>();
		when(clients.submitSmall(eq(BATCH), eq(SAMSUNG), anyString(), eq(SNAPSHOT_ID), anyMap(), any())).thenAnswer(call -> {
			resubmittedAt.set(now.get());
			return "JOB-S2";
		});
		when(clients.getJob("JOB-S2")).thenAnswer(call -> ProcessorJob.of(completed("JOB-S2", SAMSUNG, targets.get(SAMSUNG).evaluationId(), SNAPSHOT_ID)));

		var entries = select();

		assertEquals(List.of(RunStatus.COMPLETED, RunStatus.COMPLETED), statuses(entries));
		assertNotEquals("EV-S", entries.get(0).expectedEvaluationId());
		assertEquals(SNAPSHOT_ID, entries.get(0).expectedSnapshotId());
		assertEquals("EV-K", entries.get(1).expectedEvaluationId(), "a completed company is not evaluated again");
		assertEquals(START.plus(Duration.ofMinutes(5)), resubmittedAt.get(), "a short outage gets time to pass");
		verify(store).recordSmallResult(eq("EV-S"), any(), eq(null));
		verify(clients, times(1)).submitSelection(anyMap());
	}

	@Test
	void aSecondFailureIsReportedToLargeAndNotRetried() {
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(failed("JOB-S", "OUTPUT_INVALID")));
		when(clients.submitSmall(any(), anyString(), anyString(), anyString(), anyMap(), any())).thenReturn("JOB-S2");
		when(clients.getJob("JOB-S2")).thenReturn(ProcessorJob.of(failed("JOB-S2", "OUTPUT_INVALID")));

		var entries = select();

		assertEquals(List.of(RunStatus.FAILED, RunStatus.COMPLETED), statuses(entries));
		assertEquals(targets.get(SAMSUNG).evaluationId(), entries.get(0).expectedEvaluationId());
		verify(clients, times(1)).submitSmall(any(), anyString(), anyString(), anyString(), anyMap(), any());
	}

	@Test
	void invalidInputFailsTheSameWayAgainSoItIsNotRetried() {
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(failed("JOB-S", "INPUT_INVALID")));

		assertEquals(List.of(RunStatus.FAILED, RunStatus.COMPLETED), statuses(select()));

		assertEquals(START, now.get(), "nothing to wait for");
		verify(clients, never()).submitSmall(any(), anyString(), anyString(), anyString(), anyMap(), any());
	}

	@Test
	void aStuckJobDoesNotUseUpTheTimeToRecoverAnotherCompany() {
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(failed("JOB-S", "LLM_UNAVAILABLE")));
		when(clients.submitSmall(any(), anyString(), anyString(), anyString(), anyMap(), any())).thenReturn("JOB-S2");
		when(clients.getJob("JOB-S2")).thenAnswer(call -> ProcessorJob.of(completed("JOB-S2", SAMSUNG, targets.get(SAMSUNG).evaluationId(), SNAPSHOT_ID)));
		// KB finishes only in the second half of the collection time and is still collected.
		Instant late = CUTOFF.minus(Duration.ofHours(5));
		when(clients.getJob("JOB-K")).thenAnswer(call -> ProcessorJob.of(now.get().isBefore(late)
				? Map.of("jobId", "JOB-K", "status", "RUNNING") : completed("JOB-K", KB, "EV-K", KB_SNAPSHOT)));

		assertEquals(List.of(RunStatus.COMPLETED, RunStatus.COMPLETED), statuses(select()));
	}

	@Test
	void aSubmissionWithoutAnAnswerIsSentAgainOnceUnderTheSameEvaluationId() {
		targets.clear();
		when(store.pinSmall(anyString(), anyString(), anyString(), anyString())).thenAnswer(call ->
				targets.computeIfAbsent(call.getArgument(1), company -> new SmallTarget(call.getArgument(2), call.getArgument(3), null)));
		List<String> sent = new ArrayList<>();
		when(clients.submitSmall(any(), anyString(), anyString(), anyString(), anyMap(), any())).thenAnswer(call -> {
			sent.add(call.getArgument(2));
			if (sent.size() == 1) {
				throw new IllegalStateException("connection reset");
			}
			return "JOB-S";
		});

		var submissions = runner.startSmallBatch(BATCH, Map.of(SAMSUNG, SNAPSHOT_ID));

		assertEquals(new SmallSubmission("JOB-S", null), submissions.get(SAMSUNG));
		assertEquals(2, sent.size());
		assertEquals(sent.get(0), sent.get(1), "the worker answers a repeated ID with the job it already has");
		assertEquals(START.plus(Duration.ofMinutes(5)), now.get());
	}

	@Test
	void aRetryWithoutAnAnswerIsAlsoSentAgainUnderItsOwnId() {
		AtomicInteger calls = new AtomicInteger();
		List<String> sent = new ArrayList<>();
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(failed("JOB-S", "LLM_UNAVAILABLE")));
		when(store.pinSmall(anyString(), anyString(), anyString(), anyString())).thenAnswer(call -> targets.get(call.<String>getArgument(1)));
		when(clients.submitSmall(any(), anyString(), anyString(), anyString(), anyMap(), any())).thenAnswer(call -> {
			sent.add(call.getArgument(2));
			if (calls.getAndIncrement() == 0) {
				throw new IllegalStateException("connection reset");
			}
			return "JOB-S2";
		});
		when(clients.getJob("JOB-S2")).thenAnswer(call -> ProcessorJob.of(completed("JOB-S2", SAMSUNG, targets.get(SAMSUNG).evaluationId(), SNAPSHOT_ID)));

		assertEquals(List.of(RunStatus.COMPLETED, RunStatus.COMPLETED), statuses(select()));
		assertEquals(2, sent.size());
		assertEquals(sent.get(0), sent.get(1));
	}

	@Test
	void aCompanyStillWithoutAnAnswerIsNotEvaluatedAndTheOthersGoOn() {
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(failed("JOB-S", "LLM_UNAVAILABLE")));
		when(store.pinSmall(anyString(), anyString(), anyString(), anyString())).thenAnswer(call -> targets.get(call.<String>getArgument(1)));
		when(clients.submitSmall(any(), anyString(), anyString(), anyString(), anyMap(), any()))
				.thenThrow(new IllegalStateException("connection reset"));

		assertEquals(List.of(RunStatus.NOT_EVALUATED, RunStatus.COMPLETED), statuses(select()));

		verify(clients, times(2)).submitSmall(any(), anyString(), anyString(), anyString(), anyMap(), any());
	}

	@Test
	void aLargeRequestWithoutAnAnswerIsSentAgainOnceUnderTheSameSelectionId() {
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(completed("JOB-S", SAMSUNG, "EV-S", SNAPSHOT_ID)));
		List<Object> sent = new ArrayList<>();
		when(clients.submitSelection(anyMap())).thenAnswer(call -> {
			sent.add(call.<Map<String, Object>>getArgument(0).get("selectionId"));
			if (sent.size() == 1) {
				throw new IllegalStateException("connection reset");
			}
			return "JOB-large";
		});

		select();

		assertEquals(2, sent.size());
		assertEquals(sent.get(0), sent.get(1));
	}

	@Test
	void aCompanyThatCannotBeRecoveredKeepsItsFailure() {
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(failed("JOB-S", "LLM_UNAVAILABLE")));
		when(clients.getSnapshot(SNAPSHOT_ID)).thenThrow(new IllegalStateException("data service down"));

		var entries = select();

		assertEquals(List.of(RunStatus.FAILED, RunStatus.COMPLETED), statuses(entries));
		assertEquals("EV-S", entries.get(0).expectedEvaluationId());
	}

	@Test
	void nothingIsRetriedWithoutTimeBeforeTheCollectionDeadline() {
		now.set(CUTOFF.minus(Duration.ofHours(3)).minus(Duration.ofMinutes(4)));
		when(clients.getJob("JOB-S")).thenReturn(ProcessorJob.of(failed("JOB-S", "LLM_UNAVAILABLE")));

		assertEquals(List.of(RunStatus.FAILED, RunStatus.COMPLETED), statuses(select()));

		verify(clients, never()).submitSmall(any(), anyString(), anyString(), anyString(), anyMap(), any());
	}

	@Test
	void aFailedLargeIsRequestedAgainWithTheSameEntriesAndANewSelectionId() {
		var first = new SelectionStart("SEL-1", "JOB-L", List.of(
				new SelectionEntry(SAMSUNG, "EV-S", SNAPSHOT_ID, RunStatus.COMPLETED, Map.of("evaluationId", "EV-S"), null)));

		var second = runner.reselectFailed(plan(), first, terminal("LLM_UNAVAILABLE"), CUTOFF).orElseThrow();

		assertNotEquals("SEL-1", second.selectionId());
		assertEquals(first.entries(), second.entries());
		assertEquals(START.plus(Duration.ofMinutes(5)), now.get());
		verify(store).beginSelection(eq(BATCH.batchId()), eq("SEL-1"), eq(second.selectionId()), anyMap(), any());
	}

	@Test
	void aLargeResultInvalidInputOrAPassedCutoffIsNotRequestedAgain() {
		var first = new SelectionStart("SEL-1", "JOB-L", List.of());
		var done = new TerminalResult("COMPLETED", Map.of("selectionId", "SEL-1"), null, OffsetDateTime.now());

		assertTrue(runner.reselectFailed(plan(), first, done, CUTOFF).isEmpty());
		assertTrue(runner.reselectFailed(plan(), first, terminal("INPUT_INVALID"), CUTOFF).isEmpty());
		now.set(CUTOFF.minus(Duration.ofMinutes(4)));
		assertTrue(runner.reselectFailed(plan(), first, terminal("LLM_UNAVAILABLE"), CUTOFF).isEmpty());

		verify(clients, never()).submitSelection(anyMap());
	}

	private List<SelectionEntry> select() {
		return runner.selectAfterSmall(plan(), Map.of(SAMSUNG, new SmallSubmission("JOB-S", null),
				KB, new SmallSubmission("JOB-K", null)), CUTOFF).orElseThrow().entries();
	}

	private static WeeklyEvaluationPlan plan() {
		return new WeeklyEvaluationPlan(BATCH, WINDOW, PRICE_DATE, List.of(SAMSUNG, KB));
	}

	private static List<RunStatus> statuses(List<SelectionEntry> entries) {
		return entries.stream().map(SelectionEntry::runStatus).toList();
	}

	private static TerminalResult terminal(String code) {
		return new TerminalResult("FAILED", null, Map.of("code", code, "message", "fixture"), OffsetDateTime.now());
	}

	private static Map<String, Object> failed(String jobId, String code) {
		return Map.of("jobId", jobId, "status", "FAILED", "error", Map.of("code", code, "message", "fixture"));
	}

	private static Map<String, Object> completed(String jobId, String companyId, String evaluationId, String snapshotId) {
		return Map.of("jobId", jobId, "status", "COMPLETED",
				"result", result(companyId, evaluationId, snapshotId, ref("S1", ROW + "/borrowings")));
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
