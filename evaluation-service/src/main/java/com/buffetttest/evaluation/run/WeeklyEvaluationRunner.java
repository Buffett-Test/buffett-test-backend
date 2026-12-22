package com.buffetttest.evaluation.run;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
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
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.client.EvaluationClients;
import com.buffetttest.evaluation.client.ProcessorJob;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.verification.SelectionVerification;
import com.buffetttest.evaluation.verification.SmallResultCheck;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.batch.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SmallTarget;


@Service
public class WeeklyEvaluationRunner {

	private static final Logger log = LoggerFactory.getLogger(WeeklyEvaluationRunner.class);

	private final EvaluationBatchStore store;
	private final EvaluationClients clients;
	private final Clock clock;
	private final Sleeper sleeper;
	private final Duration pollInterval;
	private final Duration largeMargin;
	private final Duration lateRecordWindow;
	private final Duration retryDelay;

	@Autowired
	public WeeklyEvaluationRunner(EvaluationBatchStore store, EvaluationClients clients,
			@Value("${evaluation.small-poll-interval:PT10S}") Duration pollInterval,
			@Value("${evaluation.large-margin:PT3H}") Duration largeMargin,
			@Value("${evaluation.late-record-window:PT24H}") Duration lateRecordWindow,
			@Value("${evaluation.retry-delay:PT5M}") Duration retryDelay) {
		this(store, clients, Clock.systemUTC(), duration -> Thread.sleep(duration), pollInterval, largeMargin,
				lateRecordWindow, retryDelay);
	}

	public WeeklyEvaluationRunner(EvaluationBatchStore store, EvaluationClients clients) {
		this(store, clients, Clock.systemUTC(), duration -> Thread.sleep(duration), Duration.ofSeconds(10), Duration.ofHours(3),
				Duration.ofHours(24));
	}

	public WeeklyEvaluationRunner(EvaluationBatchStore store, EvaluationClients clients, Clock clock, Sleeper sleeper,
			Duration pollInterval, Duration largeMargin) {
		this(store, clients, clock, sleeper, pollInterval, largeMargin, Duration.ofHours(24));
	}

	public WeeklyEvaluationRunner(EvaluationBatchStore store, EvaluationClients clients, Clock clock, Sleeper sleeper,
			Duration pollInterval, Duration largeMargin, Duration lateRecordWindow) {
		this(store, clients, clock, sleeper, pollInterval, largeMargin, lateRecordWindow, Duration.ofMinutes(5));
	}

	public WeeklyEvaluationRunner(EvaluationBatchStore store, EvaluationClients clients, Clock clock, Sleeper sleeper,
			Duration pollInterval, Duration largeMargin, Duration lateRecordWindow, Duration retryDelay) {
		if (pollInterval.isNegative() || pollInterval.isZero() || largeMargin.isNegative() || lateRecordWindow.isNegative()
				|| retryDelay.isNegative()) {
			throw new IllegalArgumentException("Polling needs a positive interval and non-negative margins");
		}
		this.store = store;
		this.clients = clients;
		this.clock = clock;
		this.sleeper = sleeper;
		this.pollInterval = pollInterval;
		this.largeMargin = largeMargin;
		this.lateRecordWindow = lateRecordWindow;
		this.retryDelay = retryDelay;
	}

	Map<String, Object> prepare(EvaluationBatch batch, WeeklyEvaluationWindow window, LocalDate actualPriceDate,
			List<String> companyIds) {
		if (!batch.asOf().isEqual(window.asOf()) || actualPriceDate.isAfter(window.requestedPriceDate())) {
			throw new IllegalArgumentException("Batch cutoff or trading day is outside the weekly window");
		}
		store.register(batch, actualPriceDate);
		return clients.prepareSnapshots(window, actualPriceDate, companyIds);
	}

	public String startSmall(EvaluationBatch batch, String companyId, String snapshotId) {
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

	/**
	 * Submits every company in parallel. A submission without an acknowledgement is sent once more under the same
	 * evaluationId: the worker answers with the job it already has, so a lost answer never starts a second job.
	 */
	Map<String, SmallSubmission> startSmallBatch(EvaluationBatch batch, Map<String, String> snapshotsByCompany) {
		Map<String, String> targets = Map.copyOf(snapshotsByCompany);
		if (targets.size() > 30) {
			throw new IllegalArgumentException("Weekly evaluation supports at most 30 companies");
		}
		Map<String, SmallSubmission> submissions = submitAll(batch, targets);
		Map<String, String> unacknowledged = new LinkedHashMap<>(targets);
		unacknowledged.keySet().removeIf(companyId -> submissions.get(companyId).jobId() != null);
		if (!unacknowledged.isEmpty()) {
			log.warn("Weekly evaluation {}: Small submissions of {} were not acknowledged; sending them once more",
					batch.batchId(), unacknowledged.keySet());
			pause(retryDelay);
			submissions.putAll(submitAll(batch, unacknowledged));
		}
		return submissions;
	}

	private Map<String, SmallSubmission> submitAll(EvaluationBatch batch, Map<String, String> targets) {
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
	public Optional<SelectionStart> selectAfterSmall(WeeklyEvaluationPlan plan, Map<String, SmallSubmission> submissions) {
		return selectAfterSmall(plan, submissions, plan.window().publicationCutoff().toInstant());
	}

	/** As above, collecting until the given cutoff minus the Large margin (operator runs, decision record §45). */
	public Optional<SelectionStart> selectAfterSmall(WeeklyEvaluationPlan plan, Map<String, SmallSubmission> submissions,
			Instant cutoff) {
		Instant deadline = cutoff.minus(largeMargin);
		Map<String, SmallSubmission> current = retryFailedSmall(plan, submissions, deadline);
		List<SelectionEntry> entries = collectSmallResults(plan.batch(), plan.companyIds(), current, deadline);
		if (entries.stream().noneMatch(entry -> entry.runStatus() == RunStatus.COMPLETED)) {
			return Optional.empty();
		}
		String selectionId = "SEL-" + UUID.randomUUID();
		String jobId = submitSelectionTwice(plan.batch(), null, selectionId, entries, cutoff);
		return Optional.of(new SelectionStart(selectionId, jobId, entries));
	}

	/**
	 * One failed company makes the batch PARTIAL, which is not published. Each company whose Small job FAILED is
	 * therefore evaluated once more on its pinned snapshot with a new evaluationId; a second failure stays FAILED.
	 * The first jobs are awaited for at most half of the collection time, so a stuck job leaves time for the retries.
	 * A retry without an acknowledgement is sent once more under its own ID, as for the first submission.
	 */
	private Map<String, SmallSubmission> retryFailedSmall(WeeklyEvaluationPlan plan, Map<String, SmallSubmission> submissions,
			Instant deadline) {
		Instant start = clock.instant();
		if (!start.isBefore(deadline)) {
			return submissions;
		}
		Map<String, ProcessorJob> finished = pollUntilFinished(acknowledgedJobs(plan.companyIds(), submissions),
				start.plus(Duration.between(start, deadline).dividedBy(2)));
		List<String> failed = finished.entrySet().stream()
				.filter(job -> job.getValue().failed() && job.getValue().mayPassOnRetry())
				.map(Map.Entry::getKey).toList();
		if (failed.isEmpty() || !waitBeforeRetry(deadline)) {
			return submissions;
		}
		Map<String, SmallSubmission> current = new LinkedHashMap<>(submissions);
		for (String companyId : failed) {
			String evaluationId = store.smallTarget(plan.batch().batchId(), companyId).evaluationId();
			try {
				current.put(companyId, new SmallSubmission(recoverSmall(plan.batch(), companyId, evaluationId), null));
			} catch (RuntimeException ex) {
				log.warn("Weekly evaluation {}: retry of {} was not acknowledged ({})", plan.batch().batchId(), companyId,
						ex.getClass().getSimpleName());
				SmallTarget target = store.smallTarget(plan.batch().batchId(), companyId);
				if (!evaluationId.equals(target.evaluationId())) {
					// The new attempt is current but has no job; before that point the failed attempt stays current.
					current.put(companyId, attemptSmallSubmission(plan.batch(), companyId, target.snapshotId()));
				}
			}
		}
		log.info("Weekly evaluation {}: failed Small evaluations retried for {}", plan.batch().batchId(), failed);
		return current;
	}


	/** Gives a short outage time to pass. False, without waiting, when the limit would be reached first. */
	private boolean waitBeforeRetry(Instant limit) {
		if (!clock.instant().plus(retryDelay).isBefore(limit)) {
			return false;
		}
		pause(retryDelay);
		return true;
	}

	private static Map<String, String> acknowledgedJobs(List<String> companyIds, Map<String, SmallSubmission> submissions) {
		Map<String, String> jobs = new LinkedHashMap<>();
		for (String companyId : companyIds) {
			SmallSubmission submission = submissions.get(companyId);
			if (submission != null && submission.jobId() != null) {
				jobs.put(companyId, submission.jobId());
			}
		}
		return jobs;
	}

	List<SelectionEntry> collectSmallResults(EvaluationBatch batch, List<String> companyIds,
			Map<String, SmallSubmission> submissions, Instant deadline) {
		return collect(batch, companyIds, acknowledgedJobs(companyIds, submissions), deadline);
	}

	/**
	 * Reselection after a Small recovery (EvaluationEngine API §1): the same batch, its plan companies and pinned
	 * snapshots, the current Small attempt of each company and a new selectionId that replaces the expected one.
	 * Small jobs are read once; unfinished ones are NOT_EVALUATED.
	 */
	Optional<SelectionStart> reselect(EvaluationBatch batch, String expectedSelectionId) {
		store.requireInputs(batch);
		List<String> companyIds = store.planCompanies(batch.batchId());
		Map<String, String> jobs = new LinkedHashMap<>();
		store.smallTargets(batch.batchId()).forEach((companyId, target) -> {
			if (target.jobId() != null && companyIds.contains(companyId)) {
				jobs.put(companyId, target.jobId());
			}
		});
		List<SelectionEntry> entries = collect(batch, companyIds, jobs, clock.instant());
		if (entries.stream().noneMatch(entry -> entry.runStatus() == RunStatus.COMPLETED)) {
			return Optional.empty();
		}
		String selectionId = "SEL-" + UUID.randomUUID();
		String jobId = submitSelection(batch, expectedSelectionId, selectionId, entries);
		return Optional.of(new SelectionStart(selectionId, jobId, entries));
	}

	/**
	 * Waits for the Large job of a selection until {@code limit} and records its terminal state with the time it
	 * was stored. A superseded selection and a result stored after the publication cutoff are recorded the same
	 * way; only {@link EvaluationBatchStore#currentSelectionRecordedBy} decides what counts for publication.
	 */
	Optional<EvaluationBatchStore.TerminalResult> recordSelection(EvaluationBatch batch, String selectionId, Instant limit) {
		LocalDate priceDate = store.requireInputs(batch);
		String jobId = store.acknowledgedSelectionJob(batch.batchId(), selectionId)
				.orElseThrow(() -> new IllegalStateException("Processor has not acknowledged the selection"));
		ProcessorJob job = pollUntilFinished(Map.of(selectionId, jobId), limit).get(selectionId);
		if (job == null) {
			return Optional.empty();
		}
		if (job.completed() && (!selectionId.equals(job.result().get("selectionId"))
				|| !batch.matchesMeta(job.result().get("meta")))) {
			throw new IllegalStateException("Processor result does not match the selection");
		}
		var terminal = terminal(job);
		SelectionVerification.Verification verification = null;
		if (terminal.result() != null) {
			// The cited figures are checked against the snapshots the Small attempts were pinned to.
			Map<String, Map<String, Object>> snapshots = new HashMap<>();
			verification = SelectionVerification.verify(store.selectionRequest(selectionId), terminal.result(),
					snapshotId -> snapshots.computeIfAbsent(snapshotId, id -> weeklySnapshot(id, priceDate)));
			if (!verification.issues().isEmpty()) {
				log.warn("Selection {} of {} failed verification: {}", selectionId, batch.batchId(), verification.issues());
			}
		}
		store.recordSelectionResult(batch.batchId(), selectionId, terminal, verification);
		return Optional.of(terminal);
	}

	/** Large result collection for the weekly run: until the publication cutoff plus the late-record window. */
	Optional<EvaluationBatchStore.TerminalResult> recordSelection(WeeklyEvaluationPlan plan, String selectionId) {
		return recordSelection(plan, selectionId, plan.window().publicationCutoff().toInstant());
	}

	/** As above, until the given cutoff plus the late-record window (operator runs, decision record §45). */
	Optional<EvaluationBatchStore.TerminalResult> recordSelection(WeeklyEvaluationPlan plan, String selectionId,
			Instant cutoff) {
		return recordSelection(plan.batch(), selectionId, cutoff.plus(lateRecordWindow));
	}

	/**
	 * Requests a selection whose Large job FAILED once more, with the same entries and a new selectionId that replaces
	 * the failed one. Empty when it did not fail, would fail the same way, or the publication cutoff is too close. A
	 * completed result that did not pass {@link SelectionVerification} is not requested again.
	 */
	public Optional<SelectionStart> reselectFailed(WeeklyEvaluationPlan plan, SelectionStart failed,
			EvaluationBatchStore.TerminalResult terminal, Instant cutoff) {
		if (!terminal.mayPassOnRetry() || !waitBeforeRetry(cutoff)) {
			return Optional.empty();
		}
		String selectionId = "SEL-" + UUID.randomUUID();
		String jobId = submitSelectionTwice(plan.batch(), failed.selectionId(), selectionId, failed.entries(), cutoff);
		return Optional.of(new SelectionStart(selectionId, jobId, failed.entries()));
	}

	/** A selection request without an acknowledgement is sent once more under the same selectionId, like a Small one. */
	private String submitSelectionTwice(EvaluationBatch batch, String expectedSelectionId, String selectionId,
			List<SelectionEntry> entries, Instant cutoff) {
		try {
			return submitSelection(batch, expectedSelectionId, selectionId, entries);
		} catch (RuntimeException ex) {
			log.warn("Weekly evaluation {}: selection {} was not acknowledged ({})", batch.batchId(), selectionId,
					ex.getClass().getSimpleName());
			if (!waitBeforeRetry(cutoff)) {
				throw ex;
			}
			return submitSelection(batch, expectedSelectionId, selectionId, entries);
		}
	}

	private List<SelectionEntry> collect(EvaluationBatch batch, List<String> companyIds, Map<String, String> pending,
			Instant deadline) {
		store.requireInputs(batch);
		Map<String, ProcessorJob> finished = pollUntilFinished(pending, deadline);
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
			ProcessorJob job = finished.get(companyId);
			SelectionEntry entry = entry(batch, companyId, target, job);
			if (job != null) {
				store.recordSmallResult(target.evaluationId(), terminal(job), entry.reviewReason());
			}
			entries.add(entry);
		}
		return entries;
	}

	/** Reads the jobs until each has finished or the deadline passed; the finished ones by key (admin recovery). */
	Map<String, ProcessorJob> awaitJobs(Map<String, String> jobs, Instant deadline) {
		return pollUntilFinished(jobs, deadline);
	}

	private Map<String, ProcessorJob> pollUntilFinished(Map<String, String> jobs, Instant deadline) {
		Map<String, String> pending = new LinkedHashMap<>(jobs);
		Map<String, ProcessorJob> finished = new LinkedHashMap<>();
		while (true) {
			for (var it = pending.entrySet().iterator(); it.hasNext();) {
				var job = it.next();
				try {
					ProcessorJob state = clients.getJob(job.getValue());
					if (state.finished()) {
						finished.put(job.getKey(), state);
						it.remove();
					}
				} catch (RuntimeException ex) {
					// The job keeps its unknown state; it is retried until the deadline.
					log.warn("Processor job {} of {} could not be read ({})", job.getValue(), job.getKey(),
							ex.getClass().getSimpleName());
				}
			}
			Duration remaining = Duration.between(clock.instant(), deadline);
			if (pending.isEmpty() || remaining.isNegative() || remaining.isZero()) {
				return finished;
			}
			pause(remaining.compareTo(pollInterval) < 0 ? remaining : pollInterval);
		}
	}

	private void pause(Duration duration) {
		try {
			sleeper.sleep(duration);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while waiting for Processor jobs", ex);
		}
	}

	private SelectionEntry entry(EvaluationBatch batch, String companyId, SmallTarget target, ProcessorJob job) {
		String evaluationId = target.evaluationId();
		String snapshotId = target.snapshotId();
		if (job == null) {
			// Still queued or running, or unreadable, at the deadline.
			return new SelectionEntry(companyId, evaluationId, snapshotId, RunStatus.NOT_EVALUATED, null, null);
		}
		if (job.failed()) {
			return new SelectionEntry(companyId, evaluationId, snapshotId, RunStatus.FAILED, null, null);
		}
		Map<String, Object> result = job.result();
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
		if (!previous.evaluationId().equals(expectedEvaluationId) || previous.jobId() == null) {
			throw new IllegalStateException("Recovery requires confirmation that the current Small job failed");
		}
		ProcessorJob failed = clients.getJob(previous.jobId());
		if (!failed.failed()) {
			throw new IllegalStateException("Recovery requires confirmation that the current Small job failed");
		}
		// The failed attempt stays in the internal record before it is superseded.
		store.recordSmallResult(previous.evaluationId(), terminal(failed), null);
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
		store.beginSelection(batch.batchId(), expectedSelectionId, newSelectionId, request, now());
		String existingJobId = store.selectionJobId(batch.batchId(), newSelectionId);
		if (existingJobId != null) {
			return existingJobId;
		}
		String jobId = clients.submitSelection(request);
		store.saveSelectionJob(batch.batchId(), newSelectionId, jobId);
		return jobId;
	}

	ProcessorJob currentSelectionJob(EvaluationBatch batch, String selectionId) {
		store.requireInputs(batch);
		String jobId = store.selectionJobId(batch.batchId(), selectionId);
		if (jobId == null) {
			throw new IllegalStateException("Processor has not acknowledged the current selection");
		}
		ProcessorJob job = clients.getJob(jobId);
		store.requireCurrentSelection(batch.batchId(), selectionId);
		if (job.completed() && (!selectionId.equals(job.result().get("selectionId"))
				|| !batch.matchesMeta(job.result().get("meta")))) {
			throw new IllegalStateException("Processor result does not match the current selection");
		}
		return job;
	}

	private String submitSmall(EvaluationBatch batch, String companyId, SmallTarget target, Map<String, Object> snapshot) {
		if (target.jobId() != null) {
			return target.jobId();
		}
		// Read from the screening record each time, so a re-evaluation sends what the first submission did.
		String companyType = store.companyType(batch.batchId(), companyId).orElse(null);
		String jobId = clients.submitSmall(batch, companyId, target.evaluationId(), target.snapshotId(), snapshot, companyType);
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

	private EvaluationBatchStore.TerminalResult terminal(ProcessorJob job) {
		return new EvaluationBatchStore.TerminalResult(job.status().name(), job.result(), job.error(), now());
	}

	private OffsetDateTime now() {
		return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
	}

	private static String nextEvaluationId() {
		return "EV-" + UUID.randomUUID();
	}

	public record SmallSubmission(String jobId, String submissionError) {}

	public record SelectionStart(String selectionId, String jobId, List<SelectionEntry> entries) {}

	@FunctionalInterface
	public interface Sleeper {
		void sleep(Duration duration) throws InterruptedException;
	}
}
