package com.buffetttest.evaluation.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import com.buffetttest.evaluation.client.ProcessorJob;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.client.NotificationClient;
import com.buffetttest.evaluation.publication.PublicationRecords;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.batch.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SelectionAttempt;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SmallTarget;
import com.buffetttest.evaluation.store.EvaluationBatchStore.TerminalResult;


/**
 * {@code POST /admin/weekly/recover} (backend #50): before the publication decision, Small again for the companies
 * that failed or were never acknowledged, on their first snapshot, then a new selection in the same batch. Earlier
 * attempts stay. One run per batch at a time; the admin chat is told when it ends.
 */
class WeeklyRecoveryTest {

	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
	private static final String BATCH_ID = "2026-W51";
	private static final EvaluationBatch BATCH = new EvaluationBatch(BATCH_ID, WINDOW.asOf(), List.of());
	private static final Instant NOW = Instant.parse("2026-12-20T06:00:00Z");
	private static final OffsetDateTime T = NOW.atOffset(ZoneOffset.UTC);
	private static final Duration WAIT = Duration.ofHours(3);

	private final EvaluationBatchStore store = mock(EvaluationBatchStore.class);
	private final PublicationRecords records = mock(PublicationRecords.class);
	private final WeeklyEvaluationRunner runner = mock(WeeklyEvaluationRunner.class);
	private final NotificationClient notification = mock(NotificationClient.class);
	private final BatchRuns runs = new BatchRuns();
	private final List<Runnable> background = new ArrayList<>();
	private final WeeklyRecovery recovery = new WeeklyRecovery(store, records, runner, notification, runs,
			Clock.fixed(NOW, ZoneOffset.UTC), background::add, WAIT);
	private final Map<String, SmallTarget> targets = new HashMap<>();
	private final Map<String, TerminalResult> results = new HashMap<>();

	{
		when(records.batchScheduledAt(WINDOW.evaluationAt())).thenReturn(Optional.of(BATCH_ID));
		when(records.find(BATCH_ID)).thenReturn(Optional.empty());
		when(store.weeklyBatch(BATCH_ID)).thenReturn(Optional.of(
				new EvaluationBatchStore.WeeklyBatch(BATCH, WINDOW.requestedPriceDate(), T)));
		when(store.planCompanies(BATCH_ID)).thenReturn(List.of("A", "B", "C", "D", "E"));
		when(store.smallTargets(BATCH_ID)).thenReturn(targets);
		when(store.smallResult(anyString())).thenAnswer(call -> Optional.ofNullable(results.get(call.<String>getArgument(0))));
		// A completed, B failed, C never acknowledged, D still running, E has no snapshot.
		targets.put("A", new SmallTarget("SN-A", "EV-A", "JOB-A"));
		targets.put("B", new SmallTarget("SN-B", "EV-B", "JOB-B"));
		targets.put("C", new SmallTarget("SN-C", "EV-C", null));
		targets.put("D", new SmallTarget("SN-D", "EV-D", "JOB-D"));
		results.put("EV-A", new TerminalResult("COMPLETED", Map.of(), null, T));
		results.put("EV-B", new TerminalResult("FAILED", null, Map.of("code", "LLM_UNAVAILABLE"), T));
		when(store.selectionHistory(eq(BATCH_ID), any())).thenReturn(List.of(selection("SEL-1", "COMPLETED", true)));
	}

	@Test
	void aWeekWithoutABatchIsNotFound() {
		when(records.batchScheduledAt(any())).thenReturn(Optional.empty());

		assertEquals(new WeeklyRecovery.Refused(404, "BATCH_NOT_FOUND"), recovery.start(WINDOW));
	}

	@Test
	void aDecidedWeekIsNeverRecoveredSoTheOneDecisionStays() {
		when(records.find(BATCH_ID)).thenReturn(Optional.of(new PublicationRecords.Decision(BATCH_ID, "HELD", null,
				"NO_RESULT_BY_CUTOFF", List.of(), null, T, null, null)));

		assertEquals(new WeeklyRecovery.Refused(409, "ALREADY_DECIDED"), recovery.start(WINDOW));
		assertTrue(background.isEmpty());
	}

	@Test
	void oneRunPerBatchAtATime() {
		runs.start(BATCH_ID, BatchRuns.Kind.EVALUATION);
		assertEquals(new WeeklyRecovery.Refused(409, "EVALUATION_RUNNING"), recovery.start(WINDOW));
		runs.finish(BATCH_ID);

		assertTrue(recovery.start(WINDOW) instanceof WeeklyRecovery.Started);
		assertEquals(new WeeklyRecovery.Refused(409, "RECOVERY_RUNNING"), recovery.start(WINDOW));
		background.getFirst().run();
		assertTrue(runs.running(BATCH_ID).isEmpty(), "the run ends even when it stops early");
	}

	@Test
	void aWeekThatWasNeverEvaluatedOrIsCompleteHasNothingToRecover() {
		when(store.weeklyBatch(BATCH_ID)).thenReturn(Optional.of(
				new EvaluationBatchStore.WeeklyBatch(BATCH, WINDOW.requestedPriceDate(), null)));
		assertEquals(new WeeklyRecovery.Refused(409, "NOTHING_TO_RECOVER"), recovery.start(WINDOW));

		when(store.weeklyBatch(BATCH_ID)).thenReturn(Optional.of(
				new EvaluationBatchStore.WeeklyBatch(BATCH, WINDOW.requestedPriceDate(), T)));
		when(store.planCompanies(BATCH_ID)).thenReturn(List.of("A", "E"));
		assertEquals(new WeeklyRecovery.Refused(409, "NOTHING_TO_RECOVER"), recovery.start(WINDOW));
		assertTrue(runs.running(BATCH_ID).isEmpty());
	}

	@Test
	void aFailedOrMissingSelectionIsRecoveredEvenWhenEverySmallCompleted() {
		when(store.planCompanies(BATCH_ID)).thenReturn(List.of("A"));
		when(store.selectionHistory(eq(BATCH_ID), any())).thenReturn(List.of(selection("SEL-1", "FAILED", true)));

		assertEquals(new WeeklyRecovery.Started(BATCH_ID, List.of(), List.of()), recovery.start(WINDOW));
	}

	@Test
	void failedAndUnacknowledgedCompaniesRunAgainAndTheWeekIsSelectedAgainInTheSameBatch() {
		when(runner.awaitJobs(Map.of("D", "JOB-D"), NOW.plus(WAIT)))
				.thenReturn(Map.of("D", ProcessorJob.of(Map.of("status", "FAILED", "error", Map.of("code", "LLM_UNAVAILABLE")))));
		when(runner.recoverSmall(BATCH, "B", "EV-B")).thenReturn("JOB-B2");
		when(runner.recoverSmall(BATCH, "D", "EV-D")).thenReturn("JOB-D2");
		when(runner.startSmall(BATCH, "C", "SN-C")).thenReturn("JOB-C");
		List<SelectionEntry> entries = List.of(entry("A", RunStatus.COMPLETED), entry("B", RunStatus.COMPLETED),
				entry("C", RunStatus.COMPLETED), entry("D", RunStatus.FAILED), entry("E", RunStatus.NOT_EVALUATED));
		when(runner.reselect(BATCH, "SEL-1")).thenReturn(Optional.of(
				new WeeklyEvaluationRunner.SelectionStart("SEL-2", "JOB-L", entries)));
		when(runner.recordSelection(BATCH, "SEL-2", NOW.plus(WAIT)))
				.thenReturn(Optional.of(new TerminalResult("COMPLETED", Map.of(), null, T)));
		when(store.currentSelectionRecordedBy(eq(BATCH_ID), any())).thenReturn(Optional.of(
				new EvaluationBatchStore.RecordedSelection("SEL-2", Map.of(), T, true, false)));

		var started = recovery.start(WINDOW);

		assertEquals(new WeeklyRecovery.Started(BATCH_ID, List.of("B", "C"), List.of("D")), started);
		verify(runner, never()).recoverSmall(any(), anyString(), anyString());
		background.getFirst().run();
		var order = inOrder(runner, notification);
		order.verify(runner).awaitJobs(Map.of("D", "JOB-D"), NOW.plus(WAIT));
		order.verify(runner).recoverSmall(BATCH, "B", "EV-B");
		order.verify(runner).awaitJobs(Map.of("B", "JOB-B2", "C", "JOB-C", "D", "JOB-D2"), NOW.plus(WAIT));
		order.verify(runner).reselect(BATCH, "SEL-1");
		order.verify(runner).recordSelection(BATCH, "SEL-2", NOW.plus(WAIT));
		ArgumentCaptor<Map<String, Object>> alert = ArgumentCaptor.forClass(Map.class);
		order.verify(notification).alert(alert.capture());
		assertEquals(Map.of("kind", "RECOVERY_FINISHED", "batchId", BATCH_ID, "selectionId", "SEL-2", "evaluated", 3,
				"total", 5, "selectionStatus", "COMPLETED", "publishable", true), alert.getValue());
		verify(runner).startSmall(BATCH, "C", "SN-C");
		verify(runner, never()).recoverSmall(BATCH, "A", "EV-A");
		assertTrue(runs.running(BATCH_ID).isEmpty());
	}

	@Test
	void whenNoCompanyCompletedNoSelectionStartsAndTheAdminIsTold() {
		when(store.planCompanies(BATCH_ID)).thenReturn(List.of("B"));
		when(runner.recoverSmall(BATCH, "B", "EV-B")).thenReturn("JOB-B2");
		when(runner.reselect(BATCH, "SEL-1")).thenReturn(Optional.empty());

		recovery.start(WINDOW);
		background.getFirst().run();

		verify(runner, never()).recordSelection(any(EvaluationBatch.class), anyString(), any(Instant.class));
		ArgumentCaptor<Map<String, Object>> alert = ArgumentCaptor.forClass(Map.class);
		verify(notification).alert(alert.capture());
		assertEquals("NOT_STARTED", alert.getValue().get("selectionStatus"));
		assertEquals(null, alert.getValue().get("selectionId"));
	}

	@Test
	void aSelectionWithoutAResultInTimeIsReportedAsNotRecorded() {
		when(store.planCompanies(BATCH_ID)).thenReturn(List.of("B"));
		when(runner.recoverSmall(BATCH, "B", "EV-B")).thenReturn("JOB-B2");
		when(runner.reselect(BATCH, "SEL-1")).thenReturn(Optional.of(
				new WeeklyEvaluationRunner.SelectionStart("SEL-2", "JOB-L", List.of(entry("B", RunStatus.COMPLETED)))));
		when(runner.recordSelection(BATCH, "SEL-2", NOW.plus(WAIT))).thenReturn(Optional.empty());

		recovery.start(WINDOW);
		background.getFirst().run();

		ArgumentCaptor<Map<String, Object>> alert = ArgumentCaptor.forClass(Map.class);
		verify(notification).alert(alert.capture());
		assertEquals("NOT_RECORDED", alert.getValue().get("selectionStatus"));
		assertEquals("SEL-2", alert.getValue().get("selectionId"));
	}

	@Test
	void aRunThatStopsOnAnErrorStillTellsTheAdmin() {
		when(store.planCompanies(BATCH_ID)).thenReturn(List.of("B"));
		when(runner.recoverSmall(BATCH, "B", "EV-B")).thenThrow(new IllegalStateException("processor down"));
		when(runner.reselect(BATCH, "SEL-1")).thenThrow(new IllegalStateException("processor down"));

		recovery.start(WINDOW);
		background.getFirst().run();

		ArgumentCaptor<Map<String, Object>> alert = ArgumentCaptor.forClass(Map.class);
		verify(notification).alert(alert.capture());
		assertEquals("NOT_STARTED", alert.getValue().get("selectionStatus"));
		assertTrue(runs.running(BATCH_ID).isEmpty());
		verify(notification, never()).publish(anyMap());
	}

	private static SelectionEntry entry(String company, RunStatus status) {
		return status == RunStatus.NOT_EVALUATED ? new SelectionEntry(company, null, null, status, null, null)
				: new SelectionEntry(company, "EV-" + company, "SN-" + company, status,
						status == RunStatus.COMPLETED ? Map.of() : null, null);
	}

	private static SelectionAttempt selection(String id, String status, boolean current) {
		return new SelectionAttempt(id, "JOB-" + id, OffsetDateTime.parse("2026-12-20T01:00:00Z"), status, T, current,
				current, true, null, null, null, null, null, null);
	}
}
