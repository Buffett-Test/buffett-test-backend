package com.buffetttest.evaluation;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.buffetttest.evaluation.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.EvaluationBatchStore.SmallTarget;

@Service
class WeeklyEvaluationRunner {

	private static final Logger log = LoggerFactory.getLogger(WeeklyEvaluationRunner.class);

	private final EvaluationBatchStore store;
	private final EvaluationClients clients;
	private final Clock clock;
	private final Sleeper sleeper;
	private final Duration pollInterval;
	private final Duration largeMargin;

	@Autowired
	WeeklyEvaluationRunner(EvaluationBatchStore store, EvaluationClients clients,
			@Value("${evaluation.small-poll-interval:PT10S}") Duration pollInterval,
			@Value("${evaluation.large-margin:PT3H}") Duration largeMargin) {
		this(store, clients, Clock.systemUTC(), duration -> Thread.sleep(duration), pollInterval, largeMargin);
	}

	WeeklyEvaluationRunner(EvaluationBatchStore store, EvaluationClients clients) {
		this(store, clients, Clock.systemUTC(), duration -> Thread.sleep(duration), Duration.ofSeconds(10), Duration.ofHours(3));
	}

	WeeklyEvaluationRunner(EvaluationBatchStore store, EvaluationClients clients, Clock clock, Sleeper sleeper,
			Duration pollInterval, Duration largeMargin) {
		if (pollInterval.isNegative() || pollInterval.isZero() || largeMargin.isNegative()) {
			throw new IllegalArgumentException("Small polling needs a positive interval and a non-negative Large margin");
		}
		this.store = store;
		this.clients = clients;
		this.clock = clock;
		this.sleeper = sleeper;
		this.pollInterval = pollInterval;
		this.largeMargin = largeMargin;
	}

	Map<String, Object> prepare(EvaluationBatch batch, WeeklyEvaluationWindow window, LocalDate actualPriceDate,
			List<String> companyIds) {
		if (!batch.asOf().isEqual(window.asOf()) || actualPriceDate.isAfter(window.requestedPriceDate())) {
			throw new IllegalArgumentException("Batch cutoff or trading day is outside the weekly window");
		}
		store.register(batch, actualPriceDate);
		return clients.prepareSnapshots(window, actualPriceDate, companyIds);
	}

	String startSmall(EvaluationBatch batch, String companyId, String snapshotId) {
		LocalDate priceDate = store.requireInputs(batch);
		Map<String, Object> snapshot = weeklySnapshot(snapshotId, priceDate);
		String proposedId = nextEvaluationId();
		batch.smallRequest(companyId, proposedId, snapshotId, snapshot);
		SmallTarget target = store.pinSmall(batch.batchId(), companyId, snapshotId, proposedId);
		if (!target.snapshotId().equals(snapshotId)) {
			throw new IllegalStateException("Use the snapshot already pinned to this batch company");
		}
		return submitSmall(batch, companyId, target, snapshot);
	}

	Map<String, SmallSubmission> startSmallBatch(EvaluationBatch batch, Map<String, String> snapshotsByCompany) {
		Map<String, String> targets = Map.copyOf(snapshotsByCompany);
		if (targets.size() > 30) {
			throw new IllegalArgumentException("Weekly evaluation supports at most 30 companies");
		}
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			Map<String, CompletableFuture<SmallSubmission>> pending = new LinkedHashMap<>();
			targets.forEach((companyId, snapshotId) -> pending.put(companyId,
					CompletableFuture.supplyAsync(() -> attemptSmallSubmission(batch, companyId, snapshotId), executor)));
			Map<String, SmallSubmission> submissions = new LinkedHashMap<>();
			pending.forEach((companyId, future) -> submissions.put(companyId, future.join()));
			return submissions;
		}
	}

	private SmallSubmission attemptSmallSubmission(EvaluationBatch batch, String companyId, String snapshotId) {
		try {
			return new SmallSubmission(startSmall(batch, companyId, snapshotId), null);
		} catch (RuntimeException ex) {
			// A transport failure may happen after the worker accepted the request.
			return new SmallSubmission(null, ex.getClass().getSimpleName());
		}
	}

	/**
	 * Waits for the acknowledged Small jobs of the plan, builds one Large entry per selected company and submits the
	 * first selection of the batch. Small results are collected until the publication cutoff minus the Large margin.
	 * Returns empty when no company completed, so Large is not called for a batch without any document.
	 */
	Optional<SelectionStart> selectAfterSmall(WeeklyEvaluationPlan plan, Map<String, SmallSubmission> submissions) {
		Instant deadline = plan.window().publicationCutoff().toInstant().minus(largeMargin);
		List<SelectionEntry> entries = collectSmallResults(plan.batch(), plan.companyIds(), submissions, deadline);
		if (entries.stream().noneMatch(entry -> entry.runStatus() == RunStatus.COMPLETED)) {
			return Optional.empty();
		}
		String selectionId = "SEL-" + UUID.randomUUID();
		String jobId = submitSelection(plan.batch(), null, selectionId, entries);
		return Optional.of(new SelectionStart(selectionId, jobId, entries));
	}

	List<SelectionEntry> collectSmallResults(EvaluationBatch batch, List<String> companyIds,
			Map<String, SmallSubmission> submissions, Instant deadline) {
		store.requireInputs(batch);
		Map<String, String> pending = new LinkedHashMap<>();
		for (String companyId : companyIds) {
			SmallSubmission submission = submissions.get(companyId);
			if (submission != null && submission.jobId() != null) {
				pending.put(companyId, submission.jobId());
			}
		}
		Map<String, Map<String, Object>> finished = pollUntilFinished(pending, deadline);
		List<SelectionEntry> entries = new ArrayList<>();
		for (String companyId : companyIds) {
			String jobId = pending.get(companyId);
			if (jobId == null) {
				// No snapshot, or the submission was never acknowledged: the company was not evaluated.
				entries.add(new SelectionEntry(companyId, null, null, RunStatus.NOT_EVALUATED, null, null));
				continue;
			}
			SmallTarget target = store.smallTarget(batch.batchId(), companyId);
			if (!jobId.equals(target.jobId())) {
				throw new IllegalStateException("The Small attempt of " + companyId + " changed while collecting results");
			}
			entries.add(entry(batch, companyId, target, finished.get(companyId)));
		}
		return entries;
	}

	private Map<String, Map<String, Object>> pollUntilFinished(Map<String, String> jobs, Instant deadline) {
		Map<String, String> pending = new LinkedHashMap<>(jobs);
		Map<String, Map<String, Object>> finished = new LinkedHashMap<>();
		while (true) {
			for (var it = pending.entrySet().iterator(); it.hasNext();) {
				var job = it.next();
				try {
					Map<String, Object> state = clients.getJob(job.getValue());
					if ("COMPLETED".equals(state.get("status")) || "FAILED".equals(state.get("status"))) {
						finished.put(job.getKey(), state);
						it.remove();
					}
				} catch (RuntimeException ex) {
					// The job keeps its unknown state; it is retried until the deadline.
					log.warn("Small job {} of {} could not be read ({})", job.getValue(), job.getKey(),
							ex.getClass().getSimpleName());
				}
			}
			Duration remaining = Duration.between(clock.instant(), deadline);
			if (pending.isEmpty() || remaining.isNegative() || remaining.isZero()) {
				return finished;
			}
			try {
				sleeper.sleep(remaining.compareTo(pollInterval) < 0 ? remaining : pollInterval);
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException("Interrupted while waiting for Small jobs", ex);
			}
		}
	}

	private SelectionEntry entry(EvaluationBatch batch, String companyId, SmallTarget target, Map<String, Object> job) {
		String evaluationId = target.evaluationId();
		String snapshotId = target.snapshotId();
		if (job == null) {
			// Still queued or running, or unreadable, at the deadline.
			return new SelectionEntry(companyId, evaluationId, snapshotId, RunStatus.NOT_EVALUATED, null, null);
		}
		if ("FAILED".equals(job.get("status"))) {
			return new SelectionEntry(companyId, evaluationId, snapshotId, RunStatus.FAILED, null, null);
		}
		@SuppressWarnings("unchecked")
		Map<String, Object> result = (Map<String, Object>) job.get("result");
		String reason;
		try {
			Map<String, Object> snapshot = weeklySnapshot(snapshotId, store.requireInputs(batch));
			reason = SmallResultCheck.reviewReason(batch, companyId, evaluationId, snapshotId, snapshot, result);
		} catch (RuntimeException ex) {
			reason = "검증에 쓸 고정 스냅샷을 조회하지 못함";
		}
		return reason == null
				? new SelectionEntry(companyId, evaluationId, snapshotId, RunStatus.COMPLETED, result, null)
				: new SelectionEntry(companyId, evaluationId, snapshotId, RunStatus.COMPLETED, null, reason);
	}

	String recoverSmall(EvaluationBatch batch, String companyId, String expectedEvaluationId) {
		LocalDate priceDate = store.requireInputs(batch);
		SmallTarget previous = store.smallTarget(batch.batchId(), companyId);
		if (!previous.evaluationId().equals(expectedEvaluationId) || previous.jobId() == null
				|| !"FAILED".equals(clients.getJob(previous.jobId()).get("status"))) {
			throw new IllegalStateException("Recovery requires confirmation that the current Small job failed");
		}
		Map<String, Object> snapshot = weeklySnapshot(previous.snapshotId(), priceDate);
		String newEvaluationId = nextEvaluationId();
		batch.smallRequest(companyId, newEvaluationId, previous.snapshotId(), snapshot);
		store.replaceSmallEvaluation(batch.batchId(), companyId, expectedEvaluationId, newEvaluationId);
		return submitSmall(batch, companyId, new SmallTarget(previous.snapshotId(), newEvaluationId, null), snapshot);
	}

	String submitSelection(EvaluationBatch batch, String expectedSelectionId, String newSelectionId, List<SelectionEntry> entries) {
		store.requireInputs(batch);
		Map<String, Object> request = batch.selectionRequest(newSelectionId, entries);
		for (SelectionEntry entry : entries) {
			if (entry.runStatus() == RunStatus.NOT_EVALUATED) {
				continue;
			}
			SmallTarget target = store.smallTarget(batch.batchId(), entry.companyId());
			if (!Objects.equals(entry.expectedEvaluationId(), target.evaluationId())
					|| !Objects.equals(entry.expectedSnapshotId(), target.snapshotId())) {
				throw new IllegalStateException("Selection entry does not reference the current Small attempt");
			}
		}
		store.beginSelection(batch.batchId(), expectedSelectionId, newSelectionId, request);
		String existingJobId = store.selectionJobId(batch.batchId(), newSelectionId);
		if (existingJobId != null) {
			return existingJobId;
		}
		String jobId = clients.submitSelection(request);
		store.saveSelectionJob(batch.batchId(), newSelectionId, jobId);
		return jobId;
	}

	Map<String, Object> currentSelectionJob(EvaluationBatch batch, String selectionId) {
		store.requireInputs(batch);
		String jobId = store.selectionJobId(batch.batchId(), selectionId);
		if (jobId == null) {
			throw new IllegalStateException("Processor has not acknowledged the current selection");
		}
		Map<String, Object> job = clients.getJob(jobId);
		store.requireCurrentSelection(batch.batchId(), selectionId);
		if ("COMPLETED".equals(job.get("status"))
				&& (!(job.get("result") instanceof Map<?, ?> result) || !selectionId.equals(result.get("selectionId"))
						|| !batch.matchesMeta(result.get("meta")))) {
			throw new IllegalStateException("Processor result does not match the current selection");
		}
		return job;
	}

	private String submitSmall(EvaluationBatch batch, String companyId, SmallTarget target, Map<String, Object> snapshot) {
		if (target.jobId() != null) {
			return target.jobId();
		}
		String jobId = clients.submitSmall(batch, companyId, target.evaluationId(), target.snapshotId(), snapshot);
		store.saveSmallJob(target.evaluationId(), jobId);
		return jobId;
	}

	private Map<String, Object> weeklySnapshot(String snapshotId, LocalDate priceDate) {
		Map<String, Object> snapshot = clients.getSnapshot(snapshotId);
		if (!Integer.valueOf(2).equals(snapshot.get("schemaVersion")) || !priceDate.toString().equals(snapshot.get("priceDate"))) {
			throw new IllegalStateException("Weekly evaluation requires a v2 snapshot for the registered trading day");
		}
		return snapshot;
	}

	private static String nextEvaluationId() {
		return "EV-" + UUID.randomUUID();
	}

	record SmallSubmission(String jobId, String submissionError) {}

	record SelectionStart(String selectionId, String jobId, List<SelectionEntry> entries) {}

	@FunctionalInterface
	interface Sleeper {
		void sleep(Duration duration) throws InterruptedException;
	}
}
