package com.buffetttest.evaluation;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

import org.springframework.stereotype.Service;

import com.buffetttest.evaluation.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.EvaluationBatchStore.SmallTarget;

@Service
class WeeklyEvaluationRunner {

	private final EvaluationBatchStore store;
	private final EvaluationClients clients;

	WeeklyEvaluationRunner(EvaluationBatchStore store, EvaluationClients clients) {
		this.store = store;
		this.clients = clients;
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
}
