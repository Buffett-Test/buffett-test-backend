package com.buffetttest.evaluation.store;

import java.sql.Types;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.client.ProcessorJob;
import com.buffetttest.evaluation.verification.SelectionOutcomes;
import com.buffetttest.evaluation.verification.SelectionVerification;

@Repository
public class EvaluationBatchStore {

	private static final Set<String> COMPARABILITY = Set.of("COMPARABLE", "DATA_INSUFFICIENT", "JUDGMENT_DEFERRED",
			"MINIMUM_CONDITION_FAILED");
	private static final Set<String> TIME_STATUS = Set.of("VERIFIED", "UNVERIFIED", "CONTAMINATED");

	private final JdbcClient jdbc;
	private final JsonMapper json;

	public EvaluationBatchStore(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	@Transactional
	public void stageWeeklyPlan(WeeklyEvaluationPlan plan) {
		stageWeeklyPlan(plan, null);
	}

	/** Stages the plan with its screening record. A repeated call must select the same companies. */
	@Transactional
	public void stageWeeklyPlan(WeeklyEvaluationPlan plan, Map<String, Object> screening) {
		EvaluationBatch batch = plan.batch();
		register(batch, plan.priceDate());
		String companies = json.writeValueAsString(plan.companyIds());
		OffsetDateTime scheduledAt = plan.window().evaluationAt();
		jdbc.sql("""
				INSERT INTO evaluation_weekly_plan (batch_id, scheduled_at, company_ids, screening)
				VALUES (:batch, :scheduledAt, CAST(:companies AS jsonb), CAST(:screening AS jsonb))
				ON CONFLICT (batch_id) DO NOTHING
				""").param("batch", batch.batchId()).param("scheduledAt", scheduledAt)
				.param("companies", companies)
				.param("screening", screening == null ? null : json.writeValueAsString(screening), Types.VARCHAR).update();
		boolean matches = jdbc.sql("""
				SELECT scheduled_at = :scheduledAt AND company_ids = CAST(:companies AS jsonb)
				FROM evaluation_weekly_plan WHERE batch_id = :batch
				""").param("batch", batch.batchId()).param("scheduledAt", scheduledAt)
				.param("companies", companies).query(Boolean.class).single();
		if (!matches) {
			throw new IllegalStateException("The staged weekly plan has different inputs");
		}
	}

	public boolean hasWeeklyPlan(WeeklyEvaluationWindow window) {
		return jdbc.sql("SELECT EXISTS (SELECT 1 FROM evaluation_weekly_plan WHERE scheduled_at = :scheduledAt)")
				.param("scheduledAt", window.evaluationAt()).query(Boolean.class).single();
	}

	@Transactional
	public Optional<WeeklyEvaluationPlan> claimWeeklyPlan(WeeklyEvaluationWindow window, OffsetDateTime claimedAt) {
		return claimWeeklyPlan(window, claimedAt, false);
	}

	/** {@code beforeSchedule}: an operator run for the demo may claim before Sunday 09:00 (decision record §43). */
	@Transactional
	public Optional<WeeklyEvaluationPlan> claimWeeklyPlan(WeeklyEvaluationWindow window, OffsetDateTime claimedAt,
			boolean beforeSchedule) {
		return jdbc.sql("""
				WITH claimed AS (
				    UPDATE evaluation_weekly_plan SET claimed_at = :claimedAt
				    WHERE scheduled_at = :scheduledAt AND (:beforeSchedule OR scheduled_at <= :claimedAt) AND claimed_at IS NULL
				    RETURNING batch_id, company_ids
				)
				SELECT batch.batch_id, batch.as_of, batch.price_date, batch.conditions, claimed.company_ids
				FROM claimed JOIN evaluation_batch batch ON batch.batch_id = claimed.batch_id
				""").param("claimedAt", claimedAt).param("scheduledAt", window.evaluationAt())
				.param("beforeSchedule", beforeSchedule)
				.query((rs, row) -> new WeeklyEvaluationPlan(
						new EvaluationBatch(rs.getString("batch_id"), rs.getObject("as_of", OffsetDateTime.class)
								.withOffsetSameInstant(window.asOf().getOffset()),
								json.readValue(rs.getString("conditions"), new TypeReference<List<EvaluationBatch.Condition>>() {})),
						window, rs.getObject("price_date", LocalDate.class),
						json.readValue(rs.getString("company_ids"), new TypeReference<List<String>>() {})))
				.optional();
	}

	public void register(EvaluationBatch batch, LocalDate priceDate) {
		String conditions = json.writeValueAsString(batch.conditions());
		jdbc.sql("""
				INSERT INTO evaluation_batch (batch_id, as_of, price_date, conditions)
				VALUES (:batch, :cutoff, :priceDate, CAST(:conditions AS jsonb))
				ON CONFLICT (batch_id) DO NOTHING
				""")
				.param("batch", batch.batchId()).param("cutoff", batch.asOf())
				.param("priceDate", priceDate).param("conditions", conditions).update();
		boolean matches = jdbc.sql("""
				SELECT as_of = :cutoff AND price_date = :priceDate AND conditions = CAST(:conditions AS jsonb)
				FROM evaluation_batch WHERE batch_id = :batch
				""")
				.param("batch", batch.batchId()).param("cutoff", batch.asOf())
				.param("priceDate", priceDate).param("conditions", conditions).query(Boolean.class).single();
		if (!matches) {
			throw new IllegalStateException("The existing batch has different inputs");
		}
	}

	public LocalDate requireInputs(EvaluationBatch batch) {
		return jdbc.sql("""
				SELECT price_date FROM evaluation_batch
				WHERE batch_id = :batch AND as_of = :cutoff AND conditions = CAST(:conditions AS jsonb)
				""")
				.param("batch", batch.batchId()).param("cutoff", batch.asOf())
				.param("conditions", json.writeValueAsString(batch.conditions()))
				.query(LocalDate.class).optional()
				.orElseThrow(() -> new IllegalStateException("The request does not match a registered batch"));
	}

	@Transactional
	public SmallTarget pinSmall(String batchId, String companyId, String snapshotId, String evaluationId) {
		int inserted = jdbc.sql("""
				INSERT INTO evaluation_batch_target (batch_id, company_id, snapshot_id, evaluation_id)
				VALUES (:batch, :company, :snapshot, :evaluation)
				ON CONFLICT (batch_id, company_id) DO NOTHING
				""").param("batch", batchId).param("company", companyId)
				.param("snapshot", snapshotId).param("evaluation", evaluationId).update();
		if (inserted == 1) {
			insertSmallAttempt(batchId, companyId, evaluationId);
		}
		return smallTarget(batchId, companyId);
	}

	/** The company type the batch's screening used. Empty when it had none or the record is older than B09-04. */
	public Optional<String> companyType(String batchId, String companyId) {
		return jdbc.sql("""
				SELECT row->>'companyType'
				FROM evaluation_weekly_plan, jsonb_array_elements(COALESCE(screening->'companies', '[]'::jsonb)) row
				WHERE batch_id = :batch AND row->>'companyId' = :company AND row->>'companyType' IS NOT NULL
				""").param("batch", batchId).param("company", companyId).query(String.class).optional();
	}

	public SmallTarget smallTarget(String batchId, String companyId) {
		return jdbc.sql("""
				SELECT target.snapshot_id, target.evaluation_id, attempt.job_id
				FROM evaluation_batch_target target
				JOIN evaluation_batch_small_attempt attempt ON attempt.evaluation_id = target.evaluation_id
				WHERE target.batch_id = :batch AND target.company_id = :company
				""").param("batch", batchId).param("company", companyId)
				.query((rs, row) -> new SmallTarget(rs.getString("snapshot_id"), rs.getString("evaluation_id"),
						rs.getString("job_id"))).single();
	}

	public void saveSmallJob(String evaluationId, String jobId) {
		int updated = jdbc.sql("""
				UPDATE evaluation_batch_small_attempt SET job_id = :job
				WHERE evaluation_id = :evaluation AND (job_id IS NULL OR job_id = :job)
				""").param("evaluation", evaluationId).param("job", jobId).update();
		if (updated != 1) {
			throw new IllegalStateException("Processor job does not match the Small attempt");
		}
	}

	@Transactional
	public void replaceSmallEvaluation(String batchId, String companyId, String previousEvaluationId, String newEvaluationId) {
		if (Objects.equals(previousEvaluationId, newEvaluationId)) {
			throw new IllegalArgumentException("Small recovery requires a new evaluationId");
		}
		int updated = jdbc.sql("""
				UPDATE evaluation_batch_target SET evaluation_id = :next
				WHERE batch_id = :batch AND company_id = :company AND evaluation_id = :previous
				""").param("batch", batchId).param("company", companyId)
				.param("previous", previousEvaluationId).param("next", newEvaluationId).update();
		if (updated != 1) {
			throw new IllegalStateException("The expected Small attempt is no longer current");
		}
		insertSmallAttempt(batchId, companyId, newEvaluationId);
	}

	/** Every attempt of a company carries the snapshot pinned to the batch target by its first submission. */
	private void insertSmallAttempt(String batchId, String companyId, String evaluationId) {
		jdbc.sql("""
				INSERT INTO evaluation_batch_small_attempt (batch_id, company_id, evaluation_id, snapshot_id)
				SELECT batch_id, company_id, :evaluation, snapshot_id FROM evaluation_batch_target
				WHERE batch_id = :batch AND company_id = :company
				""").param("batch", batchId).param("company", companyId).param("evaluation", evaluationId).update();
	}

	@Transactional
	public void beginSelection(String batchId, String expectedSelectionId, String newSelectionId,
			Map<String, Object> request, OffsetDateTime beganAt) {
		String requestBody = json.writeValueAsString(request);
		int updated = jdbc.sql("""
				INSERT INTO evaluation_batch_selection (batch_id, selection_id, request_hash, request, began_at)
				VALUES (:batch, :selection, sha256(convert_to(CAST(CAST(:body AS jsonb) AS text), 'UTF8')),
				        CAST(:body AS jsonb), :beganAt)
				ON CONFLICT (selection_id) DO NOTHING
				""").param("batch", batchId).param("selection", newSelectionId).param("body", requestBody)
				.param("beganAt", beganAt).update();
		if (updated == 0) {
			requireCurrentSelection(batchId, newSelectionId);
			boolean sameRequest = jdbc.sql("""
					SELECT request_hash = sha256(convert_to(CAST(CAST(:body AS jsonb) AS text), 'UTF8'))
					FROM evaluation_batch_selection
					WHERE selection_id = :selection
					""").param("selection", newSelectionId).param("body", requestBody).query(Boolean.class).single();
			if (!sameRequest) {
				throw new IllegalStateException("The existing selection has different inputs");
			}
			return;
		}
		insertSelectionEntries(batchId, newSelectionId, request);
		int advanced = jdbc.sql("""
				UPDATE evaluation_batch SET current_selection_id = :selection
				WHERE batch_id = :batch AND current_selection_id IS NOT DISTINCT FROM :expected
				""").param("batch", batchId).param("selection", newSelectionId)
				.param("expected", expectedSelectionId, Types.VARCHAR).update();
		if (advanced != 1) {
			throw new IllegalStateException("The expected selection is no longer current");
		}
	}

	/**
	 * One row per Large entry, in request order, referencing the exact Small attempt and snapshot it was built from.
	 * The database rejects a reference to an attempt or snapshot the batch does not hold.
	 */
	private void insertSelectionEntries(String batchId, String selectionId, Map<String, Object> request) {
		if (!(request.get("entries") instanceof List<?> entries) || entries.isEmpty()) {
			throw new IllegalArgumentException("The selection request has no entries");
		}
		int position = 0;
		for (Object item : entries) {
			if (!(item instanceof Map<?, ?> entry)) {
				throw new IllegalArgumentException("A selection entry is not an object");
			}
			jdbc.sql("""
					INSERT INTO evaluation_selection_entry (batch_id, selection_id, position, company_id, evaluation_id,
					                                        snapshot_id, run_status, review_reason)
					VALUES (:batch, :selection, :position, :company, :evaluation, :snapshot, :runStatus, :reason)
					""").param("batch", batchId).param("selection", selectionId).param("position", position++)
					.param("company", text(entry.get("companyId")), Types.VARCHAR)
					.param("evaluation", text(entry.get("expectedEvaluationId")), Types.VARCHAR)
					.param("snapshot", text(entry.get("expectedSnapshotId")), Types.VARCHAR)
					.param("runStatus", text(entry.get("runStatus")), Types.VARCHAR)
					.param("reason", text(entry.get("reviewReason")), Types.VARCHAR).update();
		}
	}

	private static String text(Object value) {
		return value instanceof String text ? text : null;
	}

	public void requireCurrentSelection(String batchId, String selectionId) {
		boolean current = jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM evaluation_batch
				               WHERE batch_id = :batch AND current_selection_id = :selection)
				""").param("batch", batchId).param("selection", selectionId).query(Boolean.class).single();
		if (!current) {
			throw new IllegalStateException("The selection is no longer current");
		}
	}

	public String selectionJobId(String batchId, String selectionId) {
		return jdbc.sql("""
				SELECT selection.job_id FROM evaluation_batch batch
				JOIN evaluation_batch_selection selection
				  ON selection.batch_id = batch.batch_id AND selection.selection_id = batch.current_selection_id
				WHERE batch.batch_id = :batch AND selection.selection_id = :selection
				""").param("batch", batchId).param("selection", selectionId)
				.query((rs, row) -> new SelectionJob(rs.getString("job_id"))).optional()
				.orElseThrow(() -> new IllegalStateException("The selection is no longer current")).jobId();
	}

	public void saveSelectionJob(String batchId, String selectionId, String jobId) {
		int updated = jdbc.sql("""
				UPDATE evaluation_batch_selection SET job_id = :job
				WHERE batch_id = :batch AND selection_id = :selection AND (job_id IS NULL OR job_id = :job)
				""").param("batch", batchId).param("selection", selectionId).param("job", jobId).update();
		if (updated != 1) {
			throw new IllegalStateException("Processor job does not match the selection attempt");
		}
	}

	/** Processor job of any selection attempt of the batch, current or superseded. */
	public Optional<String> acknowledgedSelectionJob(String batchId, String selectionId) {
		return jdbc.sql("""
				SELECT job_id FROM evaluation_batch_selection
				WHERE batch_id = :batch AND selection_id = :selection AND job_id IS NOT NULL
				""").param("batch", batchId).param("selection", selectionId).query(String.class).optional();
	}

	/** Plan companies of a staged batch, in plan order. */
	public List<String> planCompanies(String batchId) {
		return jdbc.sql("SELECT company_ids FROM evaluation_weekly_plan WHERE batch_id = :batch")
				.param("batch", batchId).query(String.class).optional()
				.map(ids -> json.readValue(ids, new TypeReference<List<String>>() {}))
				.orElseThrow(() -> new IllegalStateException("The batch has no weekly plan"));
	}

	/** The registered batch with its trading day and the time its weekly plan was claimed (null before the claim). */
	public Optional<WeeklyBatch> weeklyBatch(String batchId) {
		return jdbc.sql("""
				SELECT batch.as_of, batch.price_date, batch.conditions, plan.claimed_at
				FROM evaluation_batch batch JOIN evaluation_weekly_plan plan ON plan.batch_id = batch.batch_id
				WHERE batch.batch_id = :batch
				""").param("batch", batchId)
				.query((rs, row) -> new WeeklyBatch(new EvaluationBatch(batchId,
						rs.getObject("as_of", OffsetDateTime.class).withOffsetSameInstant(java.time.ZoneOffset.ofHours(9)),
						json.readValue(rs.getString("conditions"), new TypeReference<List<EvaluationBatch.Condition>>() {})),
						rs.getObject("price_date", LocalDate.class), rs.getObject("claimed_at", OffsetDateTime.class)))
				.optional();
	}

	/** Current Small attempt per company of the batch. */
	public Map<String, SmallTarget> smallTargets(String batchId) {
		Map<String, SmallTarget> targets = new LinkedHashMap<>();
		jdbc.sql("""
				SELECT target.company_id, target.snapshot_id, target.evaluation_id, attempt.job_id
				FROM evaluation_batch_target target
				JOIN evaluation_batch_small_attempt attempt ON attempt.evaluation_id = target.evaluation_id
				WHERE target.batch_id = :batch ORDER BY target.company_id
				""").param("batch", batchId)
				.query(rs -> {
					targets.put(rs.getString("company_id"), new SmallTarget(rs.getString("snapshot_id"),
							rs.getString("evaluation_id"), rs.getString("job_id")));
				});
		return targets;
	}

	/**
	 * Records the terminal state of a Small attempt once. Recording the same state again is a no-op; a different
	 * state for an already recorded attempt is rejected. Superseded attempts are recorded the same way.
	 */
	@Transactional
	public void recordSmallResult(String evaluationId, TerminalResult terminal, String reviewReason) {
		String result = terminal.result() == null ? null : json.writeValueAsString(terminal.result());
		String error = terminal.error() == null ? null : json.writeValueAsString(terminal.error());
		// The provisional comparability the worker reported, kept apart from the final Large outcome.
		Object comparability = terminal.result() == null ? null : terminal.result().get("comparability");
		Map<?, ?> reported = comparability instanceof Map<?, ?> map ? map : Map.of();
		int updated = jdbc.sql("""
				UPDATE evaluation_batch_small_attempt
				SET status = :status, result = CAST(:result AS jsonb), error = CAST(:error AS jsonb),
				    review_reason = :reason, recorded_at = :recordedAt,
				    comparability_status = :comparability, time_status = :timeStatus
				WHERE evaluation_id = :evaluation AND job_id IS NOT NULL AND status IS NULL
				""").param("evaluation", evaluationId).param("status", terminal.status())
				.param("result", result, Types.VARCHAR).param("error", error, Types.VARCHAR)
				.param("reason", reviewReason, Types.VARCHAR).param("recordedAt", terminal.recordedAt())
				.param("comparability", SelectionOutcomes.enumValue(reported.get("status"), COMPARABILITY), Types.VARCHAR)
				.param("timeStatus", SelectionOutcomes.enumValue(reported.get("timeStatus"), TIME_STATUS), Types.VARCHAR)
				.update();
		if (updated == 1) {
			return;
		}
		boolean same = jdbc.sql("""
				SELECT status = :status AND result IS NOT DISTINCT FROM CAST(:result AS jsonb)
				       AND error IS NOT DISTINCT FROM CAST(:error AS jsonb)
				       AND review_reason IS NOT DISTINCT FROM :reason
				FROM evaluation_batch_small_attempt WHERE evaluation_id = :evaluation AND status IS NOT NULL
				""").param("evaluation", evaluationId).param("status", terminal.status())
				.param("result", result, Types.VARCHAR).param("error", error, Types.VARCHAR)
				.param("reason", reviewReason, Types.VARCHAR).query(Boolean.class).optional().orElse(false);
		if (!same) {
			throw new IllegalStateException("The Small attempt is unknown, unacknowledged or already recorded differently");
		}
	}

	/**
	 * Records the terminal state of a selection attempt once, whether or not it is still current. A completed result
	 * also stores its batch-level outcome and the final outcome of each entry (see {@link SelectionOutcomes}).
	 */
	public void recordSelectionResult(String batchId, String selectionId, TerminalResult terminal) {
		recordSelectionResult(batchId, selectionId, terminal, null);
	}

	/**
	 * As above, with the evaluation service's check of a completed result ({@link SelectionVerification}): the
	 * recomputed publication flags and the issues behind them are stored once with the result.
	 */
	@Transactional
	public void recordSelectionResult(String batchId, String selectionId, TerminalResult terminal,
			SelectionVerification.Verification verification) {
		if (verification != null && !terminal.completed()) {
			throw new IllegalArgumentException("Only a completed selection result is verified");
		}
		String result = terminal.result() == null ? null : json.writeValueAsString(terminal.result());
		String error = terminal.error() == null ? null : json.writeValueAsString(terminal.error());
		SelectionOutcomes.Split split = terminal.result() == null ? null
				: SelectionOutcomes.split(terminal.result(), selectionEntries(selectionId).stream()
						.map(entry -> new SelectionOutcomes.Entry(entry.companyId(), entry.evaluationId())).toList());
		int updated = jdbc.sql("""
				UPDATE evaluation_batch_selection
				SET status = :status, result = CAST(:result AS jsonb), error = CAST(:error AS jsonb), recorded_at = :recordedAt,
				    completion = :completion, batch_result = :batchResult, outcome_issue = :issue,
				    publishable = :publishable, normal_zero_candidates = :normalZero,
				    verification_issues = CAST(:verificationIssues AS jsonb)
				WHERE batch_id = :batch AND selection_id = :selection AND job_id IS NOT NULL AND status IS NULL
				""").param("batch", batchId).param("selection", selectionId).param("status", terminal.status())
				.param("result", result, Types.VARCHAR).param("error", error, Types.VARCHAR)
				.param("recordedAt", terminal.recordedAt())
				.param("completion", split == null ? null : split.completion(), Types.VARCHAR)
				.param("batchResult", split == null ? null : split.batchResult(), Types.VARCHAR)
				.param("issue", split == null ? null : split.issue(), Types.VARCHAR)
				.param("publishable", verification == null ? null : verification.publishable(), Types.BOOLEAN)
				.param("normalZero", verification == null ? null : verification.normalZeroCandidates(), Types.BOOLEAN)
				.param("verificationIssues", verification == null ? null : json.writeValueAsString(verification.issues()),
						Types.VARCHAR)
				.update();
		if (updated == 1) {
			if (split != null) {
				split.outcomes().forEach((companyId, outcome) -> jdbc.sql("""
						UPDATE evaluation_selection_entry SET outcome = :outcome, outcome_reason = :reason
						WHERE selection_id = :selection AND company_id = :company AND outcome IS NULL
						""").param("selection", selectionId).param("company", companyId).param("outcome", outcome.outcome())
						.param("reason", outcome.reason(), Types.VARCHAR).update());
			}
			return;
		}
		boolean same = jdbc.sql("""
				SELECT status = :status AND result IS NOT DISTINCT FROM CAST(:result AS jsonb)
				       AND error IS NOT DISTINCT FROM CAST(:error AS jsonb)
				FROM evaluation_batch_selection
				WHERE batch_id = :batch AND selection_id = :selection AND status IS NOT NULL
				""").param("batch", batchId).param("selection", selectionId).param("status", terminal.status())
				.param("result", result, Types.VARCHAR).param("error", error, Types.VARCHAR)
				.query(Boolean.class).optional().orElse(false);
		if (!same) {
			throw new IllegalStateException("The selection is unknown, unacknowledged or already recorded differently");
		}
	}

	/**
	 * The selection that was current at the cutoff, if it completed and was recorded by the cutoff. Superseded
	 * attempts and results recorded after the cutoff stay in the internal record only. The flags are the
	 * evaluation service's own check of the result (null for a result recorded without it).
	 */
	public Optional<RecordedSelection> currentSelectionRecordedBy(String batchId, OffsetDateTime cutoff) {
		return jdbc.sql("""
				SELECT selection_id, result, recorded_at, publishable, normal_zero_candidates FROM evaluation_batch_selection
				WHERE batch_id = :batch AND status = 'COMPLETED' AND recorded_at <= :cutoff
				  AND selection_id = (SELECT selection_id FROM evaluation_batch_selection
				                      WHERE batch_id = :batch AND began_at <= :cutoff
				                      ORDER BY began_at DESC LIMIT 1)
				""").param("batch", batchId).param("cutoff", cutoff)
				.query((rs, row) -> new RecordedSelection(rs.getString("selection_id"),
						json.readValue(rs.getString("result"), new TypeReference<Map<String, Object>>() {}),
						rs.getObject("recorded_at", OffsetDateTime.class), rs.getObject("publishable", Boolean.class),
						rs.getObject("normal_zero_candidates", Boolean.class)))
				.optional();
	}

	/** The entries of one selection attempt in request order, with the final outcome once its result is recorded. */
	public List<SelectionEntryRecord> selectionEntries(String selectionId) {
		return jdbc.sql("""
				SELECT company_id, evaluation_id, snapshot_id, run_status, review_reason, outcome, outcome_reason
				FROM evaluation_selection_entry WHERE selection_id = :selection ORDER BY position
				""").param("selection", selectionId)
				.query((rs, row) -> new SelectionEntryRecord(rs.getString("company_id"), rs.getString("evaluation_id"),
						rs.getString("snapshot_id"), rs.getString("run_status"), rs.getString("review_reason"),
						rs.getString("outcome"), rs.getString("outcome_reason")))
				.list();
	}

	/** The stored Small document or worker error of one attempt, current or superseded. */
	public Optional<TerminalResult> smallResult(String evaluationId) {
		return jdbc.sql("""
				SELECT status, result, error, recorded_at FROM evaluation_batch_small_attempt
				WHERE evaluation_id = :evaluation AND status IS NOT NULL
				""").param("evaluation", evaluationId)
				.query((rs, row) -> terminal(rs.getString("status"), rs.getString("result"), rs.getString("error"),
						rs.getObject("recorded_at", OffsetDateTime.class)))
				.optional();
	}

	/** The Large request of one selection attempt as it was sent. */
	public Map<String, Object> selectionRequest(String selectionId) {
		return jdbc.sql("SELECT request FROM evaluation_batch_selection WHERE selection_id = :selection AND request IS NOT NULL")
				.param("selection", selectionId).query(String.class).optional()
				.map(body -> json.readValue(body, new TypeReference<Map<String, Object>>() {}))
				.orElseThrow(() -> new IllegalStateException("The selection has no stored request"));
	}

	/** The stored Large result or worker error of one selection attempt, current or superseded. */
	public Optional<TerminalResult> selectionResult(String selectionId) {
		return jdbc.sql("""
				SELECT status, result, error, recorded_at FROM evaluation_batch_selection
				WHERE selection_id = :selection AND status IS NOT NULL
				""").param("selection", selectionId)
				.query((rs, row) -> terminal(rs.getString("status"), rs.getString("result"), rs.getString("error"),
						rs.getObject("recorded_at", OffsetDateTime.class)))
				.optional();
	}

	private List<String> issues(String body) {
		return body == null ? null : json.readValue(body, new TypeReference<List<String>>() {});
	}

	private TerminalResult terminal(String status, String result, String error, OffsetDateTime recordedAt) {
		TypeReference<Map<String, Object>> type = new TypeReference<>() {};
		return new TerminalResult(status, result == null ? null : json.readValue(result, type),
				error == null ? null : json.readValue(error, type), recordedAt);
	}

	/** Every selection attempt of the batch with its place relative to the cutoff, oldest first. */
	public List<SelectionAttempt> selectionHistory(String batchId, OffsetDateTime cutoff) {
		return jdbc.sql("""
				SELECT selection.selection_id, selection.job_id, selection.began_at, selection.status,
				       selection.completion, selection.batch_result, selection.outcome_issue,
				       selection.publishable, selection.normal_zero_candidates, selection.verification_issues,
				       selection.recorded_at, selection.selection_id = batch.current_selection_id AS current,
				       selection.selection_id = (SELECT selection_id FROM evaluation_batch_selection
				                                 WHERE batch_id = :batch AND began_at <= :cutoff
				                                 ORDER BY began_at DESC LIMIT 1) AS current_at_cutoff
				FROM evaluation_batch_selection selection
				JOIN evaluation_batch batch ON batch.batch_id = selection.batch_id
				WHERE selection.batch_id = :batch ORDER BY selection.began_at NULLS FIRST, selection.selection_id
				""").param("batch", batchId).param("cutoff", cutoff)
				.query((rs, row) -> {
					OffsetDateTime recordedAt = rs.getObject("recorded_at", OffsetDateTime.class);
					return new SelectionAttempt(rs.getString("selection_id"), rs.getString("job_id"),
							rs.getObject("began_at", OffsetDateTime.class), rs.getString("status"), recordedAt,
							rs.getBoolean("current"), rs.getBoolean("current_at_cutoff"),
							recordedAt != null && !recordedAt.isAfter(cutoff), rs.getString("completion"),
							rs.getString("batch_result"), rs.getString("outcome_issue"),
							rs.getObject("publishable", Boolean.class), rs.getObject("normal_zero_candidates", Boolean.class),
							issues(rs.getString("verification_issues")));
				}).list();
	}

	/** Every Small attempt of the batch, superseded ones included, oldest company/attempt first. */
	public List<SmallAttempt> smallHistory(String batchId) {
		return jdbc.sql("""
				SELECT attempt.company_id, attempt.evaluation_id, attempt.snapshot_id, attempt.job_id, attempt.status,
				       attempt.comparability_status, attempt.time_status, attempt.review_reason,
				       attempt.recorded_at, attempt.evaluation_id = target.evaluation_id AS current
				FROM evaluation_batch_small_attempt attempt
				JOIN evaluation_batch_target target
				  ON target.batch_id = attempt.batch_id AND target.company_id = attempt.company_id
				WHERE attempt.batch_id = :batch ORDER BY attempt.company_id, attempt.recorded_at NULLS LAST
				""").param("batch", batchId)
				.query((rs, row) -> new SmallAttempt(rs.getString("company_id"), rs.getString("evaluation_id"),
						rs.getString("job_id"), rs.getString("status"), rs.getString("review_reason"),
						rs.getObject("recorded_at", OffsetDateTime.class), rs.getBoolean("current"),
						rs.getString("snapshot_id"), rs.getString("comparability_status"), rs.getString("time_status")))
				.list();
	}

	public record SmallTarget(String snapshotId, String evaluationId, String jobId) {}

	public record WeeklyBatch(EvaluationBatch batch, LocalDate priceDate, OffsetDateTime claimedAt) {}

	/** COMPLETED with its result, or FAILED with its error, at the time the service stored it. */
	public record TerminalResult(String status, Map<String, Object> result, Map<String, Object> error, OffsetDateTime recordedAt) {
		public TerminalResult {
			Objects.requireNonNull(recordedAt, "recordedAt");
			if (!("COMPLETED".equals(status) && result != null && error == null)
					&& !("FAILED".equals(status) && result == null && error != null)) {
				throw new IllegalArgumentException("A terminal result is COMPLETED with a result or FAILED with an error");
			}
		}

		public boolean completed() {
			return "COMPLETED".equals(status);
		}

		public boolean failed() {
			return "FAILED".equals(status);
		}

		/** A failure the worker may not repeat on a new attempt ({@link ProcessorJob#mayPassOnRetry(Map)}). */
		public boolean mayPassOnRetry() {
			return failed() && ProcessorJob.mayPassOnRetry(error);
		}
	}

	/** The flags are the evaluation service's recomputation; null for a result recorded without it. */
	public record RecordedSelection(String selectionId, Map<String, Object> result, OffsetDateTime recordedAt,
			Boolean publishable, Boolean normalZeroCandidates) {}

	/**
	 * Completion and batch result are as the worker reported them; the outcome issue says why entries have no outcome.
	 * The flags and verification issues are the evaluation service's own check (null when recorded without it).
	 */
	public record SelectionAttempt(String selectionId, String jobId, OffsetDateTime beganAt, String status,
			OffsetDateTime recordedAt, boolean current, boolean currentAtCutoff, boolean recordedByCutoff,
			String completion, String batchResult, String outcomeIssue, Boolean publishable,
			Boolean normalZeroCandidates, List<String> verificationIssues) {

		/** Null status: no result recorded yet. */
		public boolean completed() {
			return "COMPLETED".equals(status);
		}
	}

	/** Comparability and time status are the provisional Small assessment, not the final Large outcome. */
	public record SmallAttempt(String companyId, String evaluationId, String jobId, String status, String reviewReason,
			OffsetDateTime recordedAt, boolean current, String snapshotId, String comparabilityStatus, String timeStatus) {}

	public record SelectionEntryRecord(String companyId, String evaluationId, String snapshotId, String runStatus,
			String reviewReason, String outcome, String outcomeReason) {}

	private record SelectionJob(String jobId) {}
}
