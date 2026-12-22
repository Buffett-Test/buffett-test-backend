package com.buffetttest.evaluation.publication;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Publication decisions (V8): one per batch, never rewritten; the hand-over result is added once. */
@Repository
public class PublicationRecords {

	private final JdbcClient jdbc;
	private final JsonMapper json;

	public PublicationRecords(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	/** {@code decision} is CANDIDATES, NO_CANDIDATES or HELD; the request is null for HELD. */
	public record Decision(String batchId, String decision, String selectionId, String holdReason, List<String> holdIssues,
			Map<String, Object> request, OffsetDateTime decidedAt, OffsetDateTime deliveredAt,
			OffsetDateTime deliveryFailedAt) {

		/** Nothing goes to the channel, for good. */
		public boolean held() {
			return "HELD".equals(decision);
		}

		boolean handOverOpen() {
			return !held() && deliveredAt == null && deliveryFailedAt == null;
		}
	}

	/** The batch whose weekly evaluation was scheduled at the given Sunday 09:00. */
	public Optional<String> batchScheduledAt(OffsetDateTime evaluationAt) {
		return jdbc.sql("SELECT batch_id FROM evaluation_weekly_plan WHERE scheduled_at = :at").param("at", evaluationAt)
				.query(String.class).optional();
	}

	/** False when the batch already has a decision, which stays as it is. */
	public boolean insert(Decision decision) {
		return jdbc.sql("""
				INSERT INTO evaluation_publication (batch_id, decision, selection_id, hold_reason, hold_issues, request,
				                                    decided_at)
				VALUES (:batch, :decision, :selection, :reason, CAST(:issues AS jsonb), CAST(:request AS jsonb), :decidedAt)
				ON CONFLICT (batch_id) DO NOTHING
				""").param("batch", decision.batchId()).param("decision", decision.decision())
				.param("selection", decision.selectionId(), Types.VARCHAR)
				.param("reason", decision.holdReason(), Types.VARCHAR)
				.param("issues", decision.held() ? json.writeValueAsString(decision.holdIssues()) : null,
						Types.VARCHAR)
				.param("request", decision.request() == null ? null : json.writeValueAsString(decision.request()), Types.VARCHAR)
				.param("decidedAt", decision.decidedAt()).update() == 1;
	}

	public Optional<Decision> find(String batchId) {
		return jdbc.sql("""
				SELECT batch_id, decision, selection_id, hold_reason, hold_issues, request, decided_at, delivered_at,
				       delivery_failed_at
				FROM evaluation_publication WHERE batch_id = :batch
				""").param("batch", batchId).query(this::decision).optional();
	}

	void delivered(String batchId, OffsetDateTime at) {
		handOver("delivered_at", batchId, at);
	}

	void deliveryFailed(String batchId, OffsetDateTime at) {
		handOver("delivery_failed_at", batchId, at);
	}

	/** Company IDs of the candidates published for the batch scheduled at that Sunday 09:00, in request order. */
	public List<String> candidates(OffsetDateTime evaluationAt) {
		return jdbc.sql("""
				SELECT candidate ->> 'companyId' FROM evaluation_publication publication
				JOIN evaluation_weekly_plan plan ON plan.batch_id = publication.batch_id
				CROSS JOIN LATERAL jsonb_array_elements(publication.request -> 'candidates') WITH ORDINALITY AS c(candidate, n)
				WHERE plan.scheduled_at = :at AND publication.decision = 'CANDIDATES'
				ORDER BY n
				""").param("at", evaluationAt).query(String.class).list();
	}

	private void handOver(String column, String batchId, OffsetDateTime at) {
		int updated = jdbc.sql("UPDATE evaluation_publication SET " + column + " = :at "
				+ "WHERE batch_id = :batch AND decision <> 'HELD' AND delivered_at IS NULL AND delivery_failed_at IS NULL")
				.param("batch", batchId).param("at", at).update();
		if (updated != 1) {
			throw new IllegalStateException("The publication of " + batchId + " is not waiting for hand-over");
		}
	}

	private Decision decision(ResultSet rs, int row) throws SQLException {
		String issues = rs.getString("hold_issues");
		String request = rs.getString("request");
		return new Decision(rs.getString("batch_id"), rs.getString("decision"), rs.getString("selection_id"),
				rs.getString("hold_reason"),
				issues == null ? null : json.readValue(issues, new TypeReference<List<String>>() {}),
				request == null ? null : json.readValue(request, new TypeReference<Map<String, Object>>() {}),
				rs.getObject("decided_at", OffsetDateTime.class), rs.getObject("delivered_at", OffsetDateTime.class),
				rs.getObject("delivery_failed_at", OffsetDateTime.class));
	}
}
