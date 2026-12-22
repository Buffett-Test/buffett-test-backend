package com.buffetttest.evaluation.run;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.client.NotificationClient;
import com.buffetttest.evaluation.publication.PublicationRecords;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SelectionAttempt;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SmallTarget;
import com.buffetttest.evaluation.store.EvaluationBatchStore.TerminalResult;
import com.buffetttest.evaluation.client.ProcessorJob;


/**
 * {@code POST /admin/weekly/recover} (backend #50). Before the publication decision only, so the one decision per
 * batch stays (decision record §30):
 * <ol>
 * <li>Small again, on the snapshot pinned to the batch, for each company whose current attempt FAILED (a new
 * evaluationId) or was never acknowledged (the same evaluationId). A job still running is awaited first; if it then
 * fails it is run again too.</li>
 * <li>A new selection in the same batch with a new selectionId that replaces the current one. Earlier attempts stay.</li>
 * <li>The admin chat gets {@code RECOVERY_FINISHED}, also when the run stops early.</li>
 * </ol>
 * One run per batch at a time, beside neither another recovery nor the first evaluation ({@link BatchRuns}).
 */
@Service
public class WeeklyRecovery {

	private static final Logger log = LoggerFactory.getLogger(WeeklyRecovery.class);

	sealed interface Outcome permits Started, Refused {}

	/** Accepted: {@code retrying} run Small again, {@code waiting} are awaited first. */
	public record Started(String batchId, List<String> retrying, List<String> waiting) implements Outcome {}

	public record Refused(int status, String error) implements Outcome {}

	private final EvaluationBatchStore store;
	private final PublicationRecords records;
	private final WeeklyEvaluationRunner runner;
	private final NotificationClient notification;
	private final BatchRuns runs;
	private final Clock clock;
	private final Executor background;
	private final Duration wait;

	@Autowired
	WeeklyRecovery(EvaluationBatchStore store, PublicationRecords records, WeeklyEvaluationRunner runner,
			NotificationClient notification, BatchRuns runs, @Value("${evaluation.recovery-wait:PT3H}") Duration wait) {
		this(store, records, runner, notification, runs, Clock.systemUTC(),
				task -> Thread.ofVirtual().name("weekly-recovery").start(task), wait);
	}

	WeeklyRecovery(EvaluationBatchStore store, PublicationRecords records, WeeklyEvaluationRunner runner,
			NotificationClient notification, BatchRuns runs, Clock clock, Executor background, Duration wait) {
		this.store = store;
		this.records = records;
		this.runner = runner;
		this.notification = notification;
		this.runs = runs;
		this.clock = clock;
		this.background = background;
		this.wait = wait;
	}

	public Outcome start(WeeklyEvaluationWindow window) {
		Optional<String> found = records.batchScheduledAt(window.evaluationAt());
		if (found.isEmpty()) {
			return new Refused(404, "BATCH_NOT_FOUND");
		}
		String batchId = found.get();
		if (records.find(batchId).isPresent()) {
			return new Refused(409, "ALREADY_DECIDED");
		}
		Optional<BatchRuns.Kind> other = runs.start(batchId, BatchRuns.Kind.RECOVERY);
		if (other.isPresent()) {
			return new Refused(409, other.get() == BatchRuns.Kind.RECOVERY ? "RECOVERY_RUNNING" : "EVALUATION_RUNNING");
		}
		try {
			var weekly = store.weeklyBatch(batchId).orElseThrow();
			Map<String, SmallTarget> targets = store.smallTargets(batchId);
			List<String> retrying = new ArrayList<>();
			Map<String, String> waiting = new LinkedHashMap<>();
			for (String companyId : store.planCompanies(batchId)) {
				SmallTarget target = targets.get(companyId);
				if (target == null) {
					continue; // No snapshot: nothing to evaluate it on.
				}
				Optional<TerminalResult> result = store.smallResult(target.evaluationId());
				if (result.map(TerminalResult::failed).orElse(target.jobId() == null)) {
					retrying.add(companyId);
				} else if (result.isEmpty()) {
					waiting.put(companyId, target.jobId());
				}
			}
			Optional<SelectionAttempt> current = store.selectionHistory(batchId, window.publicationCutoff()).stream()
					.filter(SelectionAttempt::current).findFirst();
			boolean selected = current.isPresent() && current.get().completed();
			if (weekly.claimedAt() == null || (retrying.isEmpty() && waiting.isEmpty() && selected)) {
				runs.finish(batchId);
				return new Refused(409, "NOTHING_TO_RECOVER");
			}
			String expected = current.map(SelectionAttempt::selectionId).orElse(null);
			background.execute(() -> {
				try {
					run(weekly.batch(), targets, retrying, waiting, expected);
				} finally {
					runs.finish(batchId);
				}
			});
			return new Started(batchId, List.copyOf(retrying), List.copyOf(waiting.keySet()));
		} catch (RuntimeException ex) {
			runs.finish(batchId);
			throw ex;
		}
	}

	private void run(EvaluationBatch batch, Map<String, SmallTarget> targets, List<String> retrying,
			Map<String, String> waiting, String expectedSelectionId) {
		String batchId = batch.batchId();
		Map<String, Object> alert = new LinkedHashMap<>();
		alert.put("kind", "RECOVERY_FINISHED");
		alert.put("batchId", batchId);
		alert.put("selectionId", null);
		try {
			Instant deadline = clock.instant().plus(wait);
			Map<String, ProcessorJob> finished = waiting.isEmpty() ? Map.of() : runner.awaitJobs(waiting, deadline);
			List<String> again = new ArrayList<>(retrying);
			Map<String, String> jobs = new LinkedHashMap<>();
			waiting.forEach((companyId, jobId) -> {
				ProcessorJob job = finished.get(companyId);
				if (job != null && job.failed()) {
					again.add(companyId);
				} else if (job == null) {
					jobs.put(companyId, jobId); // Still running: awaited once more with the new jobs.
				}
			});
			for (String companyId : again) {
				SmallTarget target = targets.get(companyId);
				try {
					jobs.put(companyId, target.jobId() == null ? runner.startSmall(batch, companyId, target.snapshotId())
							: runner.recoverSmall(batch, companyId, target.evaluationId()));
				} catch (RuntimeException ex) {
					log.warn("Recovery of {}: Small of {} was not started ({})", batchId, companyId,
							ex.getClass().getSimpleName());
				}
			}
			log.info("Recovery of {}: Small run again for {}, awaiting {}", batchId, again, jobs.keySet());
			if (!jobs.isEmpty()) {
				runner.awaitJobs(jobs, deadline);
			}
			// The week may have been decided while Small ran: its one decision stays, so nothing is selected again.
			if (records.find(batchId).isPresent()) {
				// The Small results it waited for still go into the internal record.
				Map<String, WeeklyEvaluationRunner.SmallSubmission> current = new LinkedHashMap<>();
				store.smallTargets(batchId).forEach((companyId, target) ->
						current.put(companyId, new WeeklyEvaluationRunner.SmallSubmission(target.jobId(), null)));
				runner.collectSmallResults(batch, store.planCompanies(batchId), current, clock.instant());
				alert.put("reason", "ALREADY_DECIDED");
				finish(alert, "NOT_STARTED", batch);
				return;
			}
			var selection = runner.reselect(batch, expectedSelectionId);
			if (selection.isEmpty()) {
				finish(alert, "NOT_STARTED", batch);
				return;
			}
			alert.put("selectionId", selection.get().selectionId());
			alert.put("evaluated", (int) selection.get().entries().stream()
					.filter(entry -> entry.runStatus() == RunStatus.COMPLETED).count());
			alert.put("total", selection.get().entries().size());
			var recorded = runner.recordSelection(batch, selection.get().selectionId(), clock.instant().plus(wait));
			if (recorded.isEmpty()) {
				alert.put("selectionStatus", "NOT_RECORDED");
				return;
			}
			alert.put("selectionStatus", recorded.get().status());
			alert.put("publishable", store.currentSelectionRecordedBy(batchId, now())
					.filter(found -> found.selectionId().equals(selection.get().selectionId()))
					.map(found -> Boolean.TRUE.equals(found.publishable())).orElse(false));
		} catch (RuntimeException ex) {
			log.error("Recovery of {} stopped ({})", batchId, ex.getClass().getSimpleName());
			if (!alert.containsKey("selectionStatus")) {
				finish(alert, alert.get("selectionId") == null ? "NOT_STARTED" : "NOT_RECORDED", batch);
			}
		} finally {
			log.info("Recovery of {} finished: {}", batchId, alert);
			notification.alert(alert);
		}
	}

	/** Without a selection, the count comes from the companies' current Small attempts. */
	private void finish(Map<String, Object> alert, String status, EvaluationBatch batch) {
		alert.put("selectionStatus", status);
		if (!alert.containsKey("evaluated")) {
			List<String> companies = store.planCompanies(batch.batchId());
			Map<String, SmallTarget> targets = store.smallTargets(batch.batchId());
			alert.put("evaluated", (int) companies.stream().map(targets::get)
					.filter(target -> target != null && store.smallResult(target.evaluationId())
							.filter(TerminalResult::completed).isPresent())
					.count());
			alert.put("total", companies.size());
		}
	}

	private OffsetDateTime now() {
		return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
	}
}
