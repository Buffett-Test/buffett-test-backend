package com.buffetttest.evaluation;

import java.sql.Types;
import java.time.LocalDate;
import java.time.OffsetDateTime;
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
			Map<String, Object> request) {
		String requestBody = json.writeValueAsString(request);
		int updated = jdbc.sql("""
				INSERT INTO evaluation_batch_selection (batch_id, selection_id, request_hash)
				VALUES (:batch, :selection, sha256(convert_to(CAST(CAST(:body AS jsonb) AS text), 'UTF8')))
				ON CONFLICT (selection_id) DO NOTHING
				""").param("batch", batchId).param("selection", newSelectionId).param("body", requestBody).update();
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

	record SmallTarget(String snapshotId, String evaluationId, String jobId) {}

	private record SelectionJob(String jobId) {}
}
