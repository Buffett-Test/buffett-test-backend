package com.buffetttest.evaluation.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.SimpleTriggerContext;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.screening.WeeklyScreeningPlanner;
import com.buffetttest.evaluation.store.EvaluationBatchStore;

class WeeklyEvaluationSchedulerTest {

	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
	private static final Instant SUNDAY_NINE_KST = WINDOW.evaluationAt().toInstant();
	private static final EvaluationBatch BATCH = new EvaluationBatch("2026-W51", WINDOW.asOf(), List.of());
	private static final WeeklyEvaluationPlan PLAN = new WeeklyEvaluationPlan(BATCH, WINDOW, WINDOW.requestedPriceDate(),
			List.of("A", "B"));

	private final EvaluationBatchStore store = mock(EvaluationBatchStore.class);
	private final WeeklyEvaluationRunner runner = mock(WeeklyEvaluationRunner.class);
	private final WeeklyScreeningPlanner planner = mock(WeeklyScreeningPlanner.class);
	private final WeeklyEvaluationScheduler scheduler = new WeeklyEvaluationScheduler(store, runner, planner);

	@Test
	void springRegistersSundayAtNineKstEvenWithAUtcSchedulerClock() {
		try (var context = new AnnotationConfigApplicationContext()) {
			context.registerBean(EvaluationBatchStore.class, () -> store);
			context.registerBean(WeeklyEvaluationRunner.class, () -> runner);
			context.registerBean(WeeklyScreeningPlanner.class, () -> planner);
			context.register(WeeklyEvaluationScheduler.class);
			context.refresh();

			var tasks = context.getBean(ScheduledTaskHolder.class).getScheduledTasks();
			assertEquals(1, tasks.size());
			var cron = assertInstanceOf(CronTask.class, tasks.iterator().next().getTask());
			var triggerContext = new SimpleTriggerContext(Clock.fixed(SUNDAY_NINE_KST.minusSeconds(1), ZoneOffset.UTC));
			assertEquals(SUNDAY_NINE_KST, cron.getTrigger().nextExecution(triggerContext));
		}
	}

	@Test
	void doesNotStartOnSaturdayOrBeforeSundayNineKst() {
		scheduler.startWeeklyEvaluation(WINDOW.asOf().toInstant());
		scheduler.startWeeklyEvaluation(SUNDAY_NINE_KST.minusSeconds(1));

		verifyNoInteractions(store, runner, planner);
	}

	@Test
	void claimsThenDispatchesOnlySnapshotsPreparedForTheSelectedCompanies() {
		when(store.hasWeeklyPlan(WINDOW)).thenReturn(true);
		when(store.claimWeeklyPlan(WINDOW, WINDOW.evaluationAt())).thenReturn(Optional.of(PLAN)).thenReturn(Optional.empty());
		when(runner.prepare(BATCH, WINDOW, PLAN.priceDate(), PLAN.companyIds())).thenReturn(Map.of(
				"snapshots", List.of(Map.of("companyId", "A", "snapshotId", "SN-A")),
				"failed", List.of(Map.of("companyId", "B", "reason", "fixture unavailable"))));
		var submissions = Map.of("A", new WeeklyEvaluationRunner.SmallSubmission("JOB-A", null));
		when(runner.startSmallBatch(BATCH, Map.of("A", "SN-A"))).thenReturn(submissions);

		scheduler.startWeeklyEvaluation(SUNDAY_NINE_KST);
		scheduler.startWeeklyEvaluation(SUNDAY_NINE_KST);

		var calls = inOrder(store, runner);
		calls.verify(store).hasWeeklyPlan(WINDOW);
		calls.verify(store).claimWeeklyPlan(WINDOW, WINDOW.evaluationAt());
		calls.verify(runner).prepare(BATCH, WINDOW, PLAN.priceDate(), PLAN.companyIds());
		calls.verify(runner).startSmallBatch(BATCH, Map.of("A", "SN-A"));
		// Company B has no snapshot; the runner reports it to Large as NOT_EVALUATED from the plan.
		calls.verify(runner).selectAfterSmall(PLAN, submissions, WINDOW.publicationCutoff().toInstant());
		calls.verify(store).hasWeeklyPlan(WINDOW);
		calls.verify(store).claimWeeklyPlan(WINDOW, WINDOW.evaluationAt());
		verifyNoMoreInteractions(store, runner);
		verifyNoInteractions(planner);
	}

	@Test
	void anOperatorCanClaimAndDispatchTheWeekBeforeSundayOnlyOnce() {
		Instant saturdayNight = WINDOW.asOf().toInstant().plusSeconds(12 * 3600);
		when(store.hasWeeklyPlan(WINDOW)).thenReturn(true);
		when(store.claimWeeklyPlan(WINDOW, saturdayNight.atOffset(ZoneOffset.ofHours(9)), true))
				.thenReturn(Optional.of(PLAN)).thenReturn(Optional.empty());

		assertEquals(Optional.of(PLAN), scheduler.claimNow(WINDOW, saturdayNight));
		assertEquals(Optional.empty(), scheduler.claimNow(WINDOW, saturdayNight), "a claimed week is not run twice");
		verifyNoInteractions(runner);
	}

	@Test
	void anOperatorDispatchCollectsSmallAndLargeByItsOwnCutoff() {
		Instant operatorCutoff = WINDOW.publicationCutoff().toInstant().plusSeconds(10 * 86400);
		when(runner.prepare(BATCH, WINDOW, PLAN.priceDate(), PLAN.companyIds())).thenReturn(Map.of(
				"snapshots", List.of(Map.of("companyId", "A", "snapshotId", "SN-A")), "failed", List.of()));
		var submissions = Map.of("A", new WeeklyEvaluationRunner.SmallSubmission("JOB-A", null));
		when(runner.startSmallBatch(BATCH, Map.of("A", "SN-A"))).thenReturn(submissions);
		when(runner.selectAfterSmall(PLAN, submissions, operatorCutoff)).thenReturn(Optional.of(
				new WeeklyEvaluationRunner.SelectionStart("SEL-1", "JOB-L", List.of())));

		scheduler.dispatch(PLAN, operatorCutoff);

		verify(runner).selectAfterSmall(PLAN, submissions, operatorCutoff);
		verify(runner).recordSelection(PLAN, "SEL-1", operatorCutoff);
	}

	@Test
	void aFailedLargeIsSelectedAgainOnceAndItsResultIsRecorded() {
		Instant cutoff = WINDOW.publicationCutoff().toInstant();
		when(runner.prepare(BATCH, WINDOW, PLAN.priceDate(), PLAN.companyIds())).thenReturn(Map.of(
				"snapshots", List.of(Map.of("companyId", "A", "snapshotId", "SN-A")), "failed", List.of()));
		var first = new WeeklyEvaluationRunner.SelectionStart("SEL-1", "JOB-L1", List.of());
		var second = new WeeklyEvaluationRunner.SelectionStart("SEL-2", "JOB-L2", List.of());
		var failed = new EvaluationBatchStore.TerminalResult("FAILED", null, Map.of("code", "LLM_UNAVAILABLE"),
				WINDOW.evaluationAt());
		when(runner.selectAfterSmall(PLAN, Map.of(), cutoff)).thenReturn(Optional.of(first));
		when(runner.recordSelection(PLAN, "SEL-1", cutoff)).thenReturn(Optional.of(failed));
		when(runner.reselectFailed(PLAN, first, failed, cutoff)).thenReturn(Optional.of(second));
		when(runner.recordSelection(PLAN, "SEL-2", cutoff)).thenReturn(Optional.of(failed));

		scheduler.dispatch(PLAN, cutoff);

		verify(runner).recordSelection(PLAN, "SEL-2", cutoff);
		verify(runner, never()).reselectFailed(PLAN, second, failed, cutoff);
	}

	@Test
	void doesNotFabricateTargetsForAWeekWithoutAPlan() {
		when(store.claimWeeklyPlan(WINDOW, WINDOW.evaluationAt())).thenReturn(Optional.empty());

		scheduler.startWeeklyEvaluation(SUNDAY_NINE_KST);

		verifyNoInteractions(runner);
	}

	@Test
	void doesNotDispatchUnexpectedCompaniesOrRetryAnAlreadyClaimedPlan() {
		when(store.hasWeeklyPlan(WINDOW)).thenReturn(true);
		when(store.claimWeeklyPlan(WINDOW, WINDOW.evaluationAt())).thenReturn(Optional.of(PLAN)).thenReturn(Optional.empty());
		when(runner.prepare(BATCH, WINDOW, PLAN.priceDate(), PLAN.companyIds())).thenReturn(Map.of(
				"snapshots", List.of(Map.of("companyId", "unselected", "snapshotId", "SN-other")), "failed", List.of()));

		scheduler.startWeeklyEvaluation(SUNDAY_NINE_KST);
		scheduler.startWeeklyEvaluation(SUNDAY_NINE_KST);

		var calls = inOrder(store, runner);
		calls.verify(store).hasWeeklyPlan(WINDOW);
		calls.verify(store).claimWeeklyPlan(WINDOW, WINDOW.evaluationAt());
		calls.verify(runner).prepare(BATCH, WINDOW, PLAN.priceDate(), PLAN.companyIds());
		calls.verify(store).hasWeeklyPlan(WINDOW);
		calls.verify(store).claimWeeklyPlan(WINDOW, WINDOW.evaluationAt());
		verifyNoMoreInteractions(store, runner);
	}

	@Test
	void screensAndStagesTheWeekBeforeClaimingWhenNoPlanExists() {
		when(store.hasWeeklyPlan(WINDOW)).thenReturn(false);
		when(planner.stage(WINDOW)).thenReturn(Optional.of(PLAN));
		when(store.claimWeeklyPlan(WINDOW, WINDOW.evaluationAt())).thenReturn(Optional.of(PLAN));
		when(runner.prepare(BATCH, WINDOW, PLAN.priceDate(), PLAN.companyIds())).thenReturn(Map.of(
				"snapshots", List.of(Map.of("companyId", "A", "snapshotId", "SN-A")), "failed", List.of()));

		scheduler.startWeeklyEvaluation(SUNDAY_NINE_KST);

		var calls = inOrder(store, planner, runner);
		calls.verify(store).hasWeeklyPlan(WINDOW);
		calls.verify(planner).stage(WINDOW);
		calls.verify(store).claimWeeklyPlan(WINDOW, WINDOW.evaluationAt());
		calls.verify(runner).prepare(BATCH, WINDOW, PLAN.priceDate(), PLAN.companyIds());
	}

	@Test
	void aFailedScreeningRegistersNothingAndDispatchesNothing() {
		when(store.hasWeeklyPlan(WINDOW)).thenReturn(false);
		when(planner.stage(WINDOW)).thenThrow(new IllegalStateException("Data service rejected screening metrics: HTTP 409"));
		when(store.claimWeeklyPlan(WINDOW, WINDOW.evaluationAt())).thenReturn(Optional.empty());

		scheduler.startWeeklyEvaluation(SUNDAY_NINE_KST);

		verifyNoInteractions(runner);
	}

	@Test
	void aPlanRequiresDistinctCompaniesAndTheAgreedCutoff() {
		assertThrows(IllegalArgumentException.class,
				() -> new WeeklyEvaluationPlan(BATCH, WINDOW, PLAN.priceDate(), List.of("A", "A")));
		EvaluationBatch wrongCutoff = new EvaluationBatch("2026-W51", WINDOW.asOf().plusDays(1), List.of());
		assertThrows(IllegalArgumentException.class,
				() -> new WeeklyEvaluationPlan(wrongCutoff, WINDOW, PLAN.priceDate(), List.of("A")));
	}

	@Test
	void aBatchIsMarkedRunningWhileItIsDispatchedSoARecoveryWaitsAndADoubleDispatchIsSkipped() {
		var runs = new BatchRuns();
		var marked = new java.util.concurrent.atomic.AtomicReference<Optional<BatchRuns.Kind>>();
		when(runner.prepare(any(), any(), any(), any())).thenAnswer(call -> {
			marked.set(runs.running("2026-W51"));
			return Map.of("snapshots", List.of());
		});
		var shared = new WeeklyEvaluationScheduler(store, runner, planner, runs);

		runs.start("2026-W51", BatchRuns.Kind.RECOVERY);
		shared.dispatch(PLAN, SUNDAY_NINE_KST);
		verify(runner, never()).prepare(any(), any(), any(), any());
		runs.finish("2026-W51");

		shared.dispatch(PLAN, SUNDAY_NINE_KST);
		assertEquals(Optional.of(BatchRuns.Kind.EVALUATION), marked.get());
		assertEquals(Optional.empty(), runs.running("2026-W51"), "finished when the dispatch returns");
	}
}
