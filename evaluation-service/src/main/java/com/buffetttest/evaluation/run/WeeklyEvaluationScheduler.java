package com.buffetttest.evaluation.run;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.screening.WeeklyScreeningPlanner;
import com.buffetttest.evaluation.store.EvaluationBatchStore;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class WeeklyEvaluationScheduler {

	private static final String KST = "Asia/Seoul";
	private static final Logger log = LoggerFactory.getLogger(WeeklyEvaluationScheduler.class);

	private final EvaluationBatchStore store;
	private final WeeklyEvaluationRunner runner;
	private final WeeklyScreeningPlanner planner;
	private final BatchRuns runs;
	private final WeeklyRunAlerts failures;

	WeeklyEvaluationScheduler(EvaluationBatchStore store, WeeklyEvaluationRunner runner, WeeklyScreeningPlanner planner) {
		this(store, runner, planner, new BatchRuns(), WeeklyRunAlerts.NONE);
	}

	/** The shared {@link BatchRuns} when the context has one (a recovery checks it), else this scheduler's own. */
	@org.springframework.beans.factory.annotation.Autowired
	WeeklyEvaluationScheduler(EvaluationBatchStore store, WeeklyEvaluationRunner runner, WeeklyScreeningPlanner planner,
			org.springframework.beans.factory.ObjectProvider<BatchRuns> runs,
			org.springframework.beans.factory.ObjectProvider<WeeklyRunAlerts> failures) {
		this(store, runner, planner, runs.getIfAvailable(BatchRuns::new),
				failures.getIfAvailable(() -> WeeklyRunAlerts.NONE));
	}

	WeeklyEvaluationScheduler(EvaluationBatchStore store, WeeklyEvaluationRunner runner, WeeklyScreeningPlanner planner,
			BatchRuns runs) {
		this(store, runner, planner, runs, WeeklyRunAlerts.NONE);
	}

	WeeklyEvaluationScheduler(EvaluationBatchStore store, WeeklyEvaluationRunner runner, WeeklyScreeningPlanner planner,
			BatchRuns runs, WeeklyRunAlerts failures) {
		this.store = store;
		this.runner = runner;
		this.planner = planner;
		this.runs = runs;
		this.failures = failures;
	}

	@Scheduled(cron = "0 0 9 * * SUN", zone = KST)
	void startWeeklyEvaluation() {
		startWeeklyEvaluation(Instant.now());
	}

	void startWeeklyEvaluation(Instant now) {
		var localTime = now.atZone(ZoneId.of(KST));
		if (localTime.getDayOfWeek() != DayOfWeek.SUNDAY) {
			return;
		}
		var window = new WeeklyEvaluationWindow(localTime.toLocalDate());
		if (now.isBefore(window.evaluationAt().toInstant())) {
			return;
		}
		screenUnlessPlanned(window);
		var plan = store.claimWeeklyPlan(window, localTime.toOffsetDateTime());
		if (plan.isEmpty()) {
			log.info("Weekly evaluation has no unclaimed plan for {}", window.evaluationAt());
			return;
		}
		dispatch(plan.get());
	}

	/**
	 * Operator run for the demo (decision record §43): screens the week if nobody staged it and claims its plan now,
	 * before Sunday 09:00. The week has one claim either way, so the Sunday schedule then finds nothing to run.
	 */
	public Optional<WeeklyEvaluationPlan> claimNow(WeeklyEvaluationWindow window, Instant now) {
		screenUnlessPlanned(window);
		return store.claimWeeklyPlan(window, now.atZone(ZoneId.of(KST)).toOffsetDateTime(), true);
	}

	/** Sunday 09:00 screening (시스템구조 §4-1). A plan staged earlier, e.g. by an operator, is kept. */
	private void screenUnlessPlanned(WeeklyEvaluationWindow window) {
		if (store.hasWeeklyPlan(window)) {
			return;
		}
		try {
			planner.stage(window);
		} catch (RuntimeException ex) {
			log.error("Weekly screening for {} failed: {}", window.evaluationAt(), ex.getMessage());
		}
	}

	/** Whether the week has a staged plan: a week that has one but cannot be claimed was already run. */
	public boolean planned(WeeklyEvaluationWindow window) {
		return store.hasWeeklyPlan(window);
	}

	void dispatch(WeeklyEvaluationPlan plan) {
		dispatch(plan, plan.window().publicationCutoff().toInstant());
	}

	/** Runs the claimed plan by the given cutoff, as the schedule does (decided at the cutoff by itself). */
	void dispatch(WeeklyEvaluationPlan plan, Instant cutoff) {
		dispatch(plan, cutoff, false);
	}

	/**
	 * Runs the claimed plan, collecting Small and Large results by the given cutoff (decision record §45). A manual run
	 * ({@code /admin/weekly/evaluate}) is published by the admin with {@code /publish}, which its finished alert says.
	 */
	public void dispatch(WeeklyEvaluationPlan plan, Instant cutoff, boolean manual) {
		String batchId = plan.batch().batchId();
		// Marked as running so an admin recovery of the same batch waits for it (backend #50).
		if (runs.start(batchId, BatchRuns.Kind.EVALUATION).isPresent()) {
			log.warn("Weekly evaluation {} is already running here; not dispatched again", batchId);
			return;
		}
		// The admin chat hears what the run could not finish (EVALUATION_FAILED) or that it finished
		// (EVALUATION_FINISHED), in the background.
		String stage = "SMALL";
		String selectionId = null;
		try {
			Map<String, Object> prepared = runner.prepare(plan.batch(), plan.window(), plan.priceDate(), plan.companyIds());
			Map<String, String> snapshots = snapshotsFor(plan, (List<?>) prepared.get("snapshots"));
			if (snapshots.isEmpty()) {
				log.warn("Weekly evaluation {} has no snapshots for its selected companies", batchId);
				failures.noSnapshots(plan, cutoff);
				return;
			}
			var submissions = runner.startSmallBatch(plan.batch(), snapshots);
			long accepted = submissions.values().stream().filter(submission -> submission.jobId() != null).count();
			log.info("Weekly evaluation {}: selected={}, snapshots={}, Small acknowledged={}",
					batchId, plan.companyIds().size(), snapshots.size(), accepted);
			var selection = runner.selectAfterSmall(plan, submissions, cutoff);
			if (selection.isEmpty()) {
				log.warn("Weekly evaluation {} has no completed Small result; Large was not requested", batchId);
				failures.noSmallResult(plan, cutoff);
				return;
			}
			stage = "LARGE";
			selectionId = selection.get().selectionId();
			failures.smallEntries(plan, selectionId, selection.get().entries(), cutoff);
			var counts = new EnumMap<EvaluationBatch.RunStatus, Long>(EvaluationBatch.RunStatus.class);
			selection.get().entries().forEach(entry -> counts.merge(entry.runStatus(), 1L, Long::sum));
			long review = selection.get().entries().stream().filter(entry -> entry.reviewReason() != null).count();
			log.info("Weekly evaluation {}: selection {} acknowledged as {} (entries {}, review {})",
					batchId, selection.get().selectionId(), selection.get().jobId(), counts, review);
			var recorded = record(plan, selection.get(), cutoff);
			if (recorded.isPresent()) {
				var again = runner.reselectFailed(plan, selection.get(), recorded.get(), cutoff);
				if (again.isPresent()) {
					log.info("Weekly evaluation {}: failed selection {} requested again as {}",
							batchId, selection.get().selectionId(), again.get().selectionId());
					selectionId = again.get().selectionId();
					recorded = record(plan, again.get(), cutoff);
				}
			}
			stage = null;
			reportLarge(plan, selectionId, selection.get().entries(), recorded, cutoff, manual);
		} catch (RuntimeException ex) {
			// Claim stays recorded. A failed response can follow an accepted worker request.
			log.error("Weekly evaluation {} stopped during dispatch ({})", batchId, ex.getClass().getSimpleName());
			if (stage != null) {
				failures.stopped(plan, stage, selectionId, ex, cutoff);
			}
		} finally {
			runs.finish(batchId);
		}
	}

	/**
	 * The last selection of the run, told to the admin chat: FAILED or not recorded in time, or COMPLETED by the cutoff
	 * with whether it passed the checks for publication. A result recorded after the cutoff is not used for this
	 * week's decision, so it is not announced as finished.
	 */
	private void reportLarge(WeeklyEvaluationPlan plan, String selectionId, List<EvaluationBatch.SelectionEntry> entries,
			Optional<EvaluationBatchStore.TerminalResult> recorded, Instant cutoff, boolean manual) {
		if (recorded.isEmpty()) {
			failures.largeNotRecorded(plan, selectionId, cutoff);
		} else if (recorded.get().failed()) {
			failures.largeFailed(plan, selectionId, recorded.get().error(), cutoff);
		} else if (recorded.get().completed() && !recorded.get().recordedAt().toInstant().isAfter(cutoff)) {
			var attempt = store.selectionHistory(plan.batch().batchId(), cutoff.atOffset(ZoneOffset.UTC)).stream()
					.filter(found -> selectionId.equals(found.selectionId())).findFirst();
			failures.finished(plan, selectionId, entries, attempt.map(EvaluationBatchStore.SelectionAttempt::batchResult)
					.orElse(null), attempt.map(found -> Boolean.TRUE.equals(found.publishable())).orElse(false), cutoff, manual);
		}
	}

	/** Recorded until the cutoff plus the late-record window; a result stored after the cutoff stays internal. */
	private Optional<EvaluationBatchStore.TerminalResult> record(WeeklyEvaluationPlan plan,
			WeeklyEvaluationRunner.SelectionStart selection, Instant cutoff) {
		String batchId = plan.batch().batchId();
		var recorded = runner.recordSelection(plan, selection.selectionId(), cutoff);
		if (recorded.isEmpty()) {
			log.warn("Weekly evaluation {}: selection {} did not finish before the record window closed",
					batchId, selection.selectionId());
		} else {
			log.info("Weekly evaluation {}: selection {} recorded as {} at {} ({} the publication cutoff)",
					batchId, selection.selectionId(), recorded.get().status(), recorded.get().recordedAt(),
					recorded.get().recordedAt().toInstant().isAfter(cutoff) ? "after" : "by");
		}
		return recorded;
	}

	private static Map<String, String> snapshotsFor(WeeklyEvaluationPlan plan, List<?> prepared) {
		Map<String, String> snapshots = new LinkedHashMap<>();
		for (Object row : prepared) {
			if (!(row instanceof Map<?, ?> fields) || !(fields.get("companyId") instanceof String companyId)
					|| !plan.companyIds().contains(companyId) || !(fields.get("snapshotId") instanceof String snapshotId)
					|| snapshotId.isBlank() || snapshots.putIfAbsent(companyId, snapshotId) != null) {
				throw new IllegalStateException("Snapshot response does not match the staged company list");
			}
		}
		return snapshots;
	}
}
