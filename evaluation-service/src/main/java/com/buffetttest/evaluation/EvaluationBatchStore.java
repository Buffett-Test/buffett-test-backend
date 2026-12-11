package com.buffetttest.evaluation;

import java.sql.Types;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class EvaluationBatchStore {

	private final JdbcClient jdbc;
	private final JsonMapper json;

	EvaluationBatchStore(JdbcClient jdbc, JsonMapper json) {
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

	boolean hasWeeklyPlan(WeeklyEvaluationWindow window) {
		return jdbc.sql("SELECT EXISTS (SELECT 1 FROM evaluation_weekly_plan WHERE scheduled_at = :scheduledAt)")
				.param("scheduledAt", window.evaluationAt()).query(Boolean.class).single();
	}

	@Transactional
	public Optional<WeeklyEvaluationPlan> claimWeeklyPlan(WeeklyEvaluationWindow window, OffsetDateTime claimedAt) {
		return jdbc.sql("""
				WITH claimed AS (
				    UPDATE evaluation_weekly_plan SET claimed_at = :claimedAt
				    WHERE scheduled_at = :scheduledAt AND scheduled_at <= :claimedAt AND claimed_at IS NULL
				    RETURNING batch_id, company_ids
				)
				SELECT batch.batch_id, batch.as_of, batch.price_date, batch.conditions, claimed.company_ids
				FROM claimed JOIN evaluation_batch batch ON batch.batch_id = claimed.batch_id
				""").param("claimedAt", claimedAt).param("scheduledAt", window.evaluationAt())
				.query((rs, row) -> new WeeklyEvaluationPlan(
						new EvaluationBatch(rs.getString("batch_id"), rs.getObject("as_of", OffsetDateTime.class)
								.withOffsetSameInstant(window.asOf().getOffset()),
								json.readValue(rs.getString("conditions"), new TypeReference<List<EvaluationBatch.Condition>>() {})),
						window, rs.getObject("price_date", LocalDate.class),
						json.readValue(rs.getString("company_ids"), new TypeReference<List<String>>() {})))
				.optional();
	}

	void register(EvaluationBatch batch, LocalDate priceDate) {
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

	LocalDate requireInputs(EvaluationBatch batch) {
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

	SmallTarget smallTarget(String batchId, String companyId) {
		return jdbc.sql("""
				SELECT target.snapshot_id, target.evaluation_id, attempt.job_id
				FROM evaluation_batch_target target
				JOIN evaluation_batch_small_attempt attempt ON attempt.evaluation_id = target.evaluation_id
				WHERE target.batch_id = :batch AND target.company_id = :company
				""").param("batch", batchId).param("company", companyId)
				.query((rs, row) -> new SmallTarget(rs.getString("snapshot_id"), rs.getString("evaluation_id"),
						rs.getString("job_id"))).single();
	}

	void saveSmallJob(String evaluationId, String jobId) {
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

	private void insertSmallAttempt(String batchId, String companyId, String evaluationId) {
		jdbc.sql("""
				INSERT INTO evaluation_batch_small_attempt (batch_id, company_id, evaluation_id)
				VALUES (:batch, :company, :evaluation)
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
		int advanced = jdbc.sql("""
				UPDATE evaluation_batch SET current_selection_id = :selection
				WHERE batch_id = :batch AND current_selection_id IS NOT DISTINCT FROM :expected
				""").param("batch", batchId).param("selection", newSelectionId)
				.param("expected", expectedSelectionId, Types.VARCHAR).update();
		if (advanced != 1) {
			throw new IllegalStateException("The expected selection is no longer current");
		}
	}

	void requireCurrentSelection(String batchId, String selectionId) {
		boolean current = jdbc.sql("""
				SELECT EXISTS (SELECT 1 FROM evaluation_batch
				               WHERE batch_id = :batch AND current_selection_id = :selection)
				""").param("batch", batchId).param("selection", selectionId).query(Boolean.class).single();
		if (!current) {
			throw new IllegalStateException("The selection is no longer current");
		}
	}

	String selectionJobId(String batchId, String selectionId) {
		return jdbc.sql("""
				SELECT selection.job_id FROM evaluation_batch batch
				JOIN evaluation_batch_selection selection
				  ON selection.batch_id = batch.batch_id AND selection.selection_id = batch.current_selection_id
				WHERE batch.batch_id = :batch AND selection.selection_id = :selection
				""").param("batch", batchId).param("selection", selectionId)
				.query((rs, row) -> new SelectionJob(rs.getString("job_id"))).optional()
				.orElseThrow(() -> new IllegalStateException("The selection is no longer current")).jobId();
	}

	void saveSelectionJob(String batchId, String selectionId, String jobId) {
		int updated = jdbc.sql("""
				UPDATE evaluation_batch_selection SET job_id = :job
				WHERE batch_id = :batch AND selection_id = :selection AND (job_id IS NULL OR job_id = :job)
				""").param("batch", batchId).param("selection", selectionId).param("job", jobId).update();
		if (updated != 1) {
			throw new IllegalStateException("Processor job does not match the selection attempt");
		}
	}

	/** Processor job of any selection attempt of the batch, current or superseded. */
	Optional<String> acknowledgedSelectionJob(String batchId, String selectionId) {
		return jdbc.sql("""
				SELECT job_id FROM evaluation_batch_selection
				WHERE batch_id = :batch AND selection_id = :selection AND job_id IS NOT NULL
				""").param("batch", batchId).param("selection", selectionId).query(String.class).optional();
	}

	/** Plan companies of a staged batch, in plan order. */
	List<String> planCompanies(String batchId) {
		return jdbc.sql("SELECT company_ids FROM evaluation_weekly_plan WHERE batch_id = :batch")
				.param("batch", batchId).query(String.class).optional()
				.map(ids -> json.readValue(ids, new TypeReference<List<String>>() {}))
				.orElseThrow(() -> new IllegalStateException("The batch has no weekly plan"));
	}

	/** Current Small attempt per company of the batch. */
	Map<String, SmallTarget> smallTargets(String batchId) {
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
		int updated = jdbc.sql("""
				UPDATE evaluation_batch_small_attempt
				SET status = :status, result = CAST(:result AS jsonb), error = CAST(:error AS jsonb),
				    review_reason = :reason, recorded_at = :recordedAt
				WHERE evaluation_id = :evaluation AND job_id IS NOT NULL AND status IS NULL
				""").param("evaluation", evaluationId).param("status", terminal.status())
				.param("result", result, Types.VARCHAR).param("error", error, Types.VARCHAR)
				.param("reason", reviewReason, Types.VARCHAR).param("recordedAt", terminal.recordedAt()).update();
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

	/** Records the terminal state of a selection attempt once, whether or not it is still current. */
	@Transactional
	public void recordSelectionResult(String batchId, String selectionId, TerminalResult terminal) {
		String result = terminal.result() == null ? null : json.writeValueAsString(terminal.result());
		String error = terminal.error() == null ? null : json.writeValueAsString(terminal.error());
		int updated = jdbc.sql("""
				UPDATE evaluation_batch_selection
				SET status = :status, result = CAST(:result AS jsonb), error = CAST(:error AS jsonb), recorded_at = :recordedAt
				WHERE batch_id = :batch AND selection_id = :selection AND job_id IS NOT NULL AND status IS NULL
				""").param("batch", batchId).param("selection", selectionId).param("status", terminal.status())
				.param("result", result, Types.VARCHAR).param("error", error, Types.VARCHAR)
				.param("recordedAt", terminal.recordedAt()).update();
		if (updated == 1) {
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
	 * attempts and results recorded after the cutoff stay in the internal record only. Verification of the result
	 * is added in B03.
	 */
	Optional<RecordedSelection> currentSelectionRecordedBy(String batchId, OffsetDateTime cutoff) {
		return jdbc.sql("""
				SELECT selection_id, result, recorded_at FROM evaluation_batch_selection
				WHERE batch_id = :batch AND status = 'COMPLETED' AND recorded_at <= :cutoff
				  AND selection_id = (SELECT selection_id FROM evaluation_batch_selection
				                      WHERE batch_id = :batch AND began_at <= :cutoff
				                      ORDER BY began_at DESC LIMIT 1)
				""").param("batch", batchId).param("cutoff", cutoff)
				.query((rs, row) -> new RecordedSelection(rs.getString("selection_id"),
						json.readValue(rs.getString("result"), new TypeReference<Map<String, Object>>() {}),
						rs.getObject("recorded_at", OffsetDateTime.class)))
				.optional();
	}

	/** Every selection attempt of the batch with its place relative to the cutoff, oldest first. */
	List<SelectionAttempt> selectionHistory(String batchId, OffsetDateTime cutoff) {
		return jdbc.sql("""
				SELECT selection.selection_id, selection.job_id, selection.began_at, selection.status,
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
							recordedAt != null && !recordedAt.isAfter(cutoff));
				}).list();
	}

	/** Every Small attempt of the batch, superseded ones included, oldest company/attempt first. */
	List<SmallAttempt> smallHistory(String batchId) {
		return jdbc.sql("""
				SELECT attempt.company_id, attempt.evaluation_id, attempt.job_id, attempt.status, attempt.review_reason,
				       attempt.recorded_at, attempt.evaluation_id = target.evaluation_id AS current
				FROM evaluation_batch_small_attempt attempt
				JOIN evaluation_batch_target target
				  ON target.batch_id = attempt.batch_id AND target.company_id = attempt.company_id
				WHERE attempt.batch_id = :batch ORDER BY attempt.company_id, attempt.recorded_at NULLS LAST
				""").param("batch", batchId)
				.query((rs, row) -> new SmallAttempt(rs.getString("company_id"), rs.getString("evaluation_id"),
						rs.getString("job_id"), rs.getString("status"), rs.getString("review_reason"),
						rs.getObject("recorded_at", OffsetDateTime.class), rs.getBoolean("current")))
				.list();
	}

	record SmallTarget(String snapshotId, String evaluationId, String jobId) {}

	/** COMPLETED with its result, or FAILED with its error, at the time the service stored it. */
	record TerminalResult(String status, Map<String, Object> result, Map<String, Object> error, OffsetDateTime recordedAt) {
		TerminalResult {
			Objects.requireNonNull(recordedAt, "recordedAt");
			if (!("COMPLETED".equals(status) && result != null && error == null)
					&& !("FAILED".equals(status) && result == null && error != null)) {
				throw new IllegalArgumentException("A terminal result is COMPLETED with a result or FAILED with an error");
			}
		}
	}

	record RecordedSelection(String selectionId, Map<String, Object> result, OffsetDateTime recordedAt) {}

	record SelectionAttempt(String selectionId, String jobId, OffsetDateTime beganAt, String status,
			OffsetDateTime recordedAt, boolean current, boolean currentAtCutoff, boolean recordedByCutoff) {}

	record SmallAttempt(String companyId, String evaluationId, String jobId, String status, String reviewReason,
			OffsetDateTime recordedAt, boolean current) {}

	private record SelectionJob(String jobId) {}
}
