package com.buffetttest.evaluation.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.client.NotificationClient;
import com.buffetttest.evaluation.screening.WeeklyScreeningPlanner;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.batch.EvaluationBatch.SelectionEntry;


/**
 * The weekly run's admin alerts, in the background: EVALUATION_FAILED once per failure the run's own retries left,
 * EVALUATION_FINISHED once when the last selection was recorded COMPLETED by the cutoff (backend #57).
 */
class WeeklyRunAlertsTest {

	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
	private static final EvaluationBatch BATCH = new EvaluationBatch("2026-W51", WINDOW.asOf(), List.of());
	private static final WeeklyEvaluationPlan PLAN = new WeeklyEvaluationPlan(BATCH, WINDOW, WINDOW.requestedPriceDate(),
			List.of("A", "B", "C"));
	private static final Instant CUTOFF = WINDOW.publicationCutoff().toInstant();
	private static final Instant NOW = Instant.parse("2026-12-20T05:00:00Z");
	private static final SelectionEntry DONE = new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED, null,
			"EVIDENCE_REVIEW");

	private final EvaluationBatchStore store = mock(EvaluationBatchStore.class);
	private final WeeklyEvaluationRunner runner = mock(WeeklyEvaluationRunner.class);
	private final NotificationClient notification = mock(NotificationClient.class);
	private final List<Runnable> background = new ArrayList<>();
	private final WeeklyRunAlerts alerts = new WeeklyRunAlerts(notification,
			Clock.fixed(NOW, ZoneOffset.UTC), background::add);
	private final WeeklyEvaluationScheduler scheduler = new WeeklyEvaluationScheduler(store, runner,
			mock(WeeklyScreeningPlanner.class), new BatchRuns(), alerts);

	private void smallRuns(Optional<WeeklyEvaluationRunner.SelectionStart> selection) {
		when(runner.prepare(BATCH, WINDOW, PLAN.priceDate(), PLAN.companyIds())).thenReturn(Map.of(
				"snapshots", List.of(Map.of("companyId", "A", "snapshotId", "SN-A")), "failed", List.of()));
		when(runner.startSmallBatch(BATCH, Map.of("A", "SN-A"))).thenReturn(Map.of());
		when(runner.selectAfterSmall(PLAN, Map.of(), CUTOFF)).thenReturn(selection);
	}

	private static EvaluationBatchStore.TerminalResult terminal(String status) {
		return "COMPLETED".equals(status)
				? new EvaluationBatchStore.TerminalResult(status, Map.of("selectionId", "SEL"), null, WINDOW.evaluationAt())
				: new EvaluationBatchStore.TerminalResult(status, null, Map.of("code", "LLM_UNAVAILABLE"),
						WINDOW.evaluationAt());
	}

	/** Runs what the dispatch left in the background and returns the alerts it handed over. */
	private List<Map<String, Object>> sent() {
		background.forEach(Runnable::run);
		@SuppressWarnings("unchecked")
		ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass((Class<Map<String, Object>>) (Class<?>) Map.class);
		verify(notification, org.mockito.Mockito.atLeast(0)).alert(captor.capture());
		return captor.getAllValues();
	}

	@Test
	void smallFailuresLeftAfterTheRetryAreToldOnceWithTheWeekAndTheDecisionTime() {
		var selection = new WeeklyEvaluationRunner.SelectionStart("SEL-1", "JOB-L", List.of(DONE,
				new SelectionEntry("B", null, null, RunStatus.FAILED, null, null),
				new SelectionEntry("C", null, null, RunStatus.NOT_EVALUATED, null, null)));
		smallRuns(Optional.of(selection));
		when(runner.recordSelection(PLAN, "SEL-1", CUTOFF)).thenReturn(Optional.of(terminal("COMPLETED")));

		scheduler.dispatch(PLAN, CUTOFF);

		List<Map<String, Object>> alerts = sent();
		assertEquals(List.of("EVALUATION_FAILED", "EVALUATION_FINISHED"), alerts.stream().map(alert -> alert.get("kind")).toList(),
				"a completed selection adds no LARGE alert; the finished one follows the SMALL failure");
		assertEquals(false, alerts.get(1).get("publishable"));
		assertEquals(1, alerts.get(1).get("evaluated"));
		assertEquals(3, alerts.get(1).get("total"));
		Map<String, Object> expected = new LinkedHashMap<>();
		expected.put("kind", "EVALUATION_FAILED");
		expected.put("batchId", "2026-W51");
		expected.put("selectionId", "SEL-1");
		expected.put("reason", "SMALL");
		expected.put("detail", "재시도 뒤에도 3곳 중 실패 1곳, 미평가 1곳이 남아 이 상태로 선정을 요청했습니다");
		expected.put("occurredAt", "2026-12-20T14:00:00+09:00");
		expected.put("sunday", "2026-12-20");
		expected.put("decisionAt", "2026-12-21T09:00:00+09:00");
		assertEquals(expected, alerts.getFirst());
	}

	/** The recorded attempt of SEL-1 as the publication would read it at the cutoff. */
	private void attempt(String selectionId, String batchResult, Boolean publishable) {
		when(store.selectionHistory(BATCH.batchId(), CUTOFF.atOffset(ZoneOffset.UTC))).thenReturn(List.of(
				new EvaluationBatchStore.SelectionAttempt(selectionId, "JOB-L", WINDOW.evaluationAt(), "COMPLETED",
						WINDOW.evaluationAt(), true, true, true, "COMPLETE", batchResult, null, publishable, false, List.of())));
	}

	@Test
	void aRunThatFinishesIsToldOnceWithTheResultAndWhetherItCanBePublished() {
		smallRuns(Optional.of(new WeeklyEvaluationRunner.SelectionStart("SEL-1", "JOB-L", List.of(DONE))));
		when(runner.recordSelection(PLAN, "SEL-1", CUTOFF)).thenReturn(Optional.of(terminal("COMPLETED")));
		attempt("SEL-1", "SELECTED", true);

		scheduler.dispatch(PLAN, CUTOFF);

		List<Map<String, Object>> alerts = sent();
		assertEquals(1, alerts.size());
		Map<String, Object> expected = new LinkedHashMap<>();
		expected.put("kind", "EVALUATION_FINISHED");
		expected.put("batchId", "2026-W51");
		expected.put("selectionId", "SEL-1");
		expected.put("sunday", "2026-12-20");
		expected.put("evaluated", 1);
		expected.put("total", 1);
		expected.put("batchResult", "SELECTED");
		expected.put("publishable", true);
		expected.put("decisionAt", "2026-12-21T09:00:00+09:00");
		expected.put("manual", false);
		expected.put("occurredAt", "2026-12-20T14:00:00+09:00");
		assertEquals(expected, alerts.getFirst());
	}

	@Test
	void aManualRunSaysSoSoTheAdminPublishesIt() {
		smallRuns(Optional.of(new WeeklyEvaluationRunner.SelectionStart("SEL-1", "JOB-L", List.of(DONE))));
		when(runner.recordSelection(PLAN, "SEL-1", CUTOFF)).thenReturn(Optional.of(terminal("COMPLETED")));
		attempt("SEL-1", "NO_MATCH", false);

		scheduler.dispatch(PLAN, CUTOFF, true);

		List<Map<String, Object>> alerts = sent();
		assertEquals(1, alerts.size());
		assertEquals(true, alerts.getFirst().get("manual"));
		assertEquals(false, alerts.getFirst().get("publishable"));
		assertEquals("NO_MATCH", alerts.getFirst().get("batchResult"));
	}

	@Test
	void aSelectionRecordedAfterTheCutoffIsNotAnnouncedAsFinished() {
		smallRuns(Optional.of(new WeeklyEvaluationRunner.SelectionStart("SEL-1", "JOB-L", List.of(DONE))));
		when(runner.recordSelection(PLAN, "SEL-1", CUTOFF)).thenReturn(Optional.of(new EvaluationBatchStore.TerminalResult(
				"COMPLETED", Map.of("selectionId", "SEL-1"), null, CUTOFF.plusSeconds(1).atOffset(ZoneOffset.UTC))));

		scheduler.dispatch(PLAN, CUTOFF);

		assertTrue(sent().isEmpty());
	}

	@Test
	void noCompletedSmallResultIsASmallFailureWithoutASelection() {
		smallRuns(Optional.empty());

		scheduler.dispatch(PLAN, CUTOFF);

		List<Map<String, Object>> alerts = sent();
		assertEquals(1, alerts.size());
		assertEquals("SMALL", alerts.getFirst().get("reason"));
		assertNull(alerts.getFirst().get("selectionId"));
		verify(runner, never()).recordSelection(any(WeeklyEvaluationPlan.class), any(), any());
	}

	@Test
	void noSnapshotAtAllIsASmallFailure() {
		when(runner.prepare(BATCH, WINDOW, PLAN.priceDate(), PLAN.companyIds()))
				.thenReturn(Map.of("snapshots", List.of(), "failed", List.of()));

		scheduler.dispatch(PLAN, CUTOFF);

		assertEquals(List.of("SMALL"), sent().stream().map(alert -> alert.get("reason")).toList());
	}

	@Test
	void aLargeFailedAgainAfterItsOneRetryIsToldOnceForTheLastSelection() {
		var first = new WeeklyEvaluationRunner.SelectionStart("SEL-1", "JOB-L1", List.of(DONE));
		var second = new WeeklyEvaluationRunner.SelectionStart("SEL-2", "JOB-L2", List.of(DONE));
		smallRuns(Optional.of(first));
		when(runner.recordSelection(PLAN, "SEL-1", CUTOFF)).thenReturn(Optional.of(terminal("FAILED")));
		when(runner.reselectFailed(PLAN, first, terminal("FAILED"), CUTOFF)).thenReturn(Optional.of(second));
		when(runner.recordSelection(PLAN, "SEL-2", CUTOFF)).thenReturn(Optional.of(terminal("FAILED")));

		scheduler.dispatch(PLAN, CUTOFF);

		List<Map<String, Object>> alerts = sent();
		assertEquals(1, alerts.size());
		assertEquals("LARGE", alerts.getFirst().get("reason"));
		assertEquals("SEL-2", alerts.getFirst().get("selectionId"));
		assertEquals("선정(Large)이 실패했습니다(LLM_UNAVAILABLE)", alerts.getFirst().get("detail"));
	}

	@Test
	void aLargeRetryThatPassesIsToldAsFinishedForTheRetriedSelection() {
		var first = new WeeklyEvaluationRunner.SelectionStart("SEL-1", "JOB-L1", List.of(DONE));
		var second = new WeeklyEvaluationRunner.SelectionStart("SEL-2", "JOB-L2", List.of(DONE));
		smallRuns(Optional.of(first));
		when(runner.recordSelection(PLAN, "SEL-1", CUTOFF)).thenReturn(Optional.of(terminal("FAILED")));
		when(runner.reselectFailed(PLAN, first, terminal("FAILED"), CUTOFF)).thenReturn(Optional.of(second));
		when(runner.recordSelection(PLAN, "SEL-2", CUTOFF)).thenReturn(Optional.of(terminal("COMPLETED")));

		scheduler.dispatch(PLAN, CUTOFF);

		List<Map<String, Object>> alerts = sent();
		assertEquals(1, alerts.size(), "no failure alert for the first try that the retry replaced");
		assertEquals("EVALUATION_FINISHED", alerts.getFirst().get("kind"));
		assertEquals("SEL-2", alerts.getFirst().get("selectionId"));
	}

	@Test
	void aSelectionNotRecordedInTimeIsALargeFailure() {
		smallRuns(Optional.of(new WeeklyEvaluationRunner.SelectionStart("SEL-1", "JOB-L", List.of(DONE))));
		when(runner.recordSelection(PLAN, "SEL-1", CUTOFF)).thenReturn(Optional.empty());

		scheduler.dispatch(PLAN, CUTOFF);

		List<Map<String, Object>> alerts = sent();
		assertEquals(1, alerts.size());
		assertEquals("LARGE", alerts.getFirst().get("reason"));
		assertTrue(((String) alerts.getFirst().get("detail")).contains("기록 기한"));
	}

	@Test
	void aRunThatStopsIsToldWithTheStageItWasIn() {
		smallRuns(Optional.of(new WeeklyEvaluationRunner.SelectionStart("SEL-1", "JOB-L", List.of(DONE))));
		when(runner.recordSelection(PLAN, "SEL-1", CUTOFF)).thenThrow(new IllegalStateException("result mismatch"));

		scheduler.dispatch(PLAN, CUTOFF);

		List<Map<String, Object>> alerts = sent();
		assertEquals(1, alerts.size());
		assertEquals("LARGE", alerts.getFirst().get("reason"));
		assertEquals("평가가 중간에 멈췄습니다(IllegalStateException)", alerts.getFirst().get("detail"));
	}

	@Test
	void theAlertNeitherDelaysTheRunNorChangesWhatItRecords() {
		var first = new WeeklyEvaluationRunner.SelectionStart("SEL-1", "JOB-L1", List.of(DONE,
				new SelectionEntry("B", null, null, RunStatus.FAILED, null, null)));
		smallRuns(Optional.of(first));
		when(runner.recordSelection(PLAN, "SEL-1", CUTOFF)).thenReturn(Optional.of(terminal("FAILED")));
		doThrow(new IllegalStateException("notification down")).when(notification).alert(any());

		scheduler.dispatch(PLAN, CUTOFF);

		// The run went on to record and to the one retry before any alert was handed over.
		verify(runner).recordSelection(PLAN, "SEL-1", CUTOFF);
		verify(runner).reselectFailed(PLAN, first, terminal("FAILED"), CUTOFF);
		verify(notification, never()).alert(any());
		assertEquals(2, background.size());
		background.forEach(task -> {
			try {
				task.run();
			} catch (IllegalStateException expected) {
				// a failed hand-over stays in its background thread
			}
		});
		verify(notification, times(2)).alert(any());
	}

	@Test
	void theAdminRecoveryHasNoWayToRaiseIt() {
		// The recovery reports with RECOVERY_FINISHED; it is built without these alerts and never dispatches a week.
		for (var constructor : WeeklyRecovery.class.getDeclaredConstructors()) {
			for (var type : constructor.getParameterTypes()) {
				assertTrue(type != WeeklyRunAlerts.class && type != WeeklyEvaluationScheduler.class,
						constructor + " takes " + type);
			}
		}
	}
}
