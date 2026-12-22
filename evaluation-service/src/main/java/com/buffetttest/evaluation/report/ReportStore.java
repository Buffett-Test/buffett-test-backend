package com.buffetttest.evaluation.report;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Report records (V7): issued once per publishable selection, frozen, revocable once, never deleted. */
@Repository
public class ReportStore {

	private final JdbcClient jdbc;
	private final JsonMapper json;

	public ReportStore(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	public record ReportRecord(String reportId, String batchId, String selectionId, OffsetDateTime issuedAt,
			OffsetDateTime revokedAt, String revokeReason) {}

	/** False when the selection already has a live report (another issuer won). */
	public boolean insert(String reportId, String batchId, String selectionId, byte[] tokenHash, Map<String, Object> report,
			OffsetDateTime issuedAt) {
		return jdbc.sql("""
				INSERT INTO evaluation_report (report_id, batch_id, selection_id, token_hash, report, issued_at)
				VALUES (:report, :batch, :selection, :hash, CAST(:body AS jsonb), :issuedAt)
				ON CONFLICT (selection_id) WHERE revoked_at IS NULL DO NOTHING
				""").param("report", reportId).param("batch", batchId).param("selection", selectionId)
				.param("hash", tokenHash).param("body", json.writeValueAsString(report)).param("issuedAt", issuedAt)
				.update() == 1;
	}

	Optional<ReportRecord> liveReport(String selectionId) {
		return jdbc.sql(SELECT + " WHERE selection_id = :selection AND revoked_at IS NULL")
				.param("selection", selectionId).query(this::record).optional();
	}

	public Optional<ReportRecord> report(String reportId) {
		return jdbc.sql(SELECT + " WHERE report_id = :report").param("report", reportId).query(this::record).optional();
	}

	/** Every report of the batch, oldest first, revoked ones included. */
	public List<ReportRecord> reports(String batchId) {
		return jdbc.sql(SELECT + " WHERE batch_id = :batch ORDER BY issued_at, report_id").param("batch", batchId)
				.query(this::record).list();
	}

	/** The frozen body and issue time (KST) of a live report, by token hash. */
	Optional<Map<String, Object>> liveBody(byte[] tokenHash) {
		return jdbc.sql("SELECT report, issued_at FROM evaluation_report WHERE token_hash = :hash AND revoked_at IS NULL")
				.param("hash", tokenHash).query(this::bodyRow).optional();
	}

	/** The frozen body and issue time (KST) of a report, live or revoked. */
	Optional<Map<String, Object>> body(String reportId) {
		return jdbc.sql("SELECT report, issued_at FROM evaluation_report WHERE report_id = :report")
				.param("report", reportId).query(this::bodyRow).optional();
	}

	private Map<String, Object> bodyRow(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
		Map<String, Object> body = new LinkedHashMap<>(
				json.readValue(rs.getString("report"), new TypeReference<Map<String, Object>>() {}));
		body.put("issuedAt", kst(rs.getObject("issued_at", OffsetDateTime.class)));
		return body;
	}

	public static String kst(OffsetDateTime at) {
		return at.atZoneSameInstant(KST).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
	}

	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	/** False when the report is unknown or already revoked. */
	boolean revoke(String reportId, String reason, OffsetDateTime at) {
		return jdbc.sql("""
				UPDATE evaluation_report SET revoked_at = :at, revoke_reason = :reason
				WHERE report_id = :report AND revoked_at IS NULL
				""").param("report", reportId).param("reason", reason).param("at", at).update() == 1;
	}

	/** Company names from the batch's screening record, where it has them. */
	public Map<String, String> companyNames(String batchId) {
		Map<String, String> names = new LinkedHashMap<>();
		jdbc.sql("""
				SELECT row->>'companyId' AS company_id, row->>'name' AS name
				FROM evaluation_weekly_plan, jsonb_array_elements(COALESCE(screening->'selected', '[]'::jsonb)) row
				WHERE batch_id = :batch AND row->>'name' IS NOT NULL
				""").param("batch", batchId)
				.query((rs, row) -> names.put(rs.getString("company_id"), rs.getString("name"))).list();
		return names;
	}

	private static final String SELECT = """
			SELECT report_id, batch_id, selection_id, issued_at, revoked_at, revoke_reason FROM evaluation_report""";

	private ReportRecord record(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
		return new ReportRecord(rs.getString("report_id"), rs.getString("batch_id"), rs.getString("selection_id"),
				rs.getObject("issued_at", OffsetDateTime.class), rs.getObject("revoked_at", OffsetDateTime.class),
				rs.getString("revoke_reason"));
	}
}
