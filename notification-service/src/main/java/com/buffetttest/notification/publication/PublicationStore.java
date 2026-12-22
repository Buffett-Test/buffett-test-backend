package com.buffetttest.notification.publication;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.buffetttest.notification.telegram.TelegramFailure;
import tools.jackson.databind.json.JsonMapper;

/** Publication records (V1): one per selectionId, frozen once POSTED, FAILED or UNKNOWN, never deleted. */
@Repository
class PublicationStore {

	private final JdbcClient jdbc;
	private final JsonMapper json;

	PublicationStore(JdbcClient jdbc, JsonMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	record Row(String selectionId, String message, PostState status, int attempts, OffsetDateTime firstAttemptAt,
			OffsetDateTime postedAt, TelegramFailure failure) {}

	/** Inserts the request unless the selection exists; true when the stored request has the same JSON value. */
	boolean insertOrMatch(Publication publication, Map<?, ?> request, String message, OffsetDateTime acceptedAt) {
		String body = json.writeValueAsString(request);
		jdbc.sql("""
				INSERT INTO publication (selection_id, kind, request, message, accepted_at, status)
				VALUES (:selection, :kind, CAST(:request AS jsonb), :message, :acceptedAt, 'ACCEPTED')
				ON CONFLICT (selection_id) DO NOTHING
				""").param("selection", publication.selectionId()).param("kind", publication.kind().name())
				.param("request", body).param("message", message).param("acceptedAt", acceptedAt).update();
		return jdbc.sql("SELECT request = CAST(:request AS jsonb) FROM publication WHERE selection_id = :selection")
				.param("selection", publication.selectionId()).param("request", body).query(Boolean.class).single();
	}

	/** What a publication says, for the admin's PUBLISHED alert: its kind, how many candidates, and the as-of time. */
	record Summary(String kind, int candidates, OffsetDateTime asOf) {}

	Optional<Summary> summary(String selectionId) {
		return jdbc.sql("""
				SELECT kind, jsonb_array_length(request -> 'candidates') AS candidates, request ->> 'asOf' AS as_of
				FROM publication WHERE selection_id = :selection
				""").param("selection", selectionId)
				.query((rs, row) -> new Summary(rs.getString("kind"), rs.getInt("candidates"),
						rs.getString("as_of") == null ? null : OffsetDateTime.parse(rs.getString("as_of"))))
				.optional();
	}

	Optional<Row> find(String selectionId) {
		return jdbc.sql(SELECT + " WHERE selection_id = :selection").param("selection", selectionId)
				.query(this::row).optional();
	}

	/**
	 * Claims the oldest publication due for a Telegram call and records the start of that call, in one statement.
	 * Only a publication with no recorded start is claimed, so a send is never started twice.
	 */
	Optional<Row> claimDue(OffsetDateTime now) {
		return jdbc.sql("""
				UPDATE publication SET send_started_at = :now, attempts = attempts + 1,
				       first_attempt_at = COALESCE(first_attempt_at, :now), next_attempt_at = NULL
				WHERE selection_id = (SELECT selection_id FROM publication
				                      WHERE status = 'ACCEPTED' AND send_started_at IS NULL
				                        AND (next_attempt_at IS NULL OR next_attempt_at <= :now)
				                      ORDER BY accepted_at, selection_id LIMIT 1 FOR UPDATE SKIP LOCKED)
				  AND status = 'ACCEPTED' AND send_started_at IS NULL
				RETURNING selection_id, message, status, attempts, first_attempt_at, posted_at, error_code
				""").param("now", now).query(this::row).optional();
	}

	void posted(String selectionId, long messageId, OffsetDateTime at) {
		requireOne(selectionId, jdbc.sql("""
				UPDATE publication SET status = 'POSTED', posted_at = :at, message_id = :messageId, finished_at = :at
				WHERE selection_id = :selection AND status = 'ACCEPTED'
				""").param("selection", selectionId).param("at", at).param("messageId", messageId).update());
	}

	/** FAILED when it is certainly not on the channel, UNKNOWN when it may be. */
	void ended(String selectionId, TelegramFailure failure, OffsetDateTime at) {
		requireOne(selectionId, jdbc.sql("""
				UPDATE publication SET status = :status, error_code = :error, finished_at = :at
				WHERE selection_id = :selection AND status = 'ACCEPTED'
				""").param("selection", selectionId).param("status", PostState.of(failure).name())
				.param("error", failure.code()).param("at", at).update());
	}

	/** Telegram certainly did not post: the start is cleared and the next call waits until {@code nextAt}. */
	void retryAt(String selectionId, OffsetDateTime nextAt) {
		requireOne(selectionId, jdbc.sql("""
				UPDATE publication SET send_started_at = NULL, next_attempt_at = :at
				WHERE selection_id = :selection AND status = 'ACCEPTED'
				""").param("selection", selectionId).param("at", nextAt).update());
	}

	/** After a restart: every send that was started and never judged may have been posted. */
	List<String> markInterruptedUnknown(OffsetDateTime at) {
		return jdbc.sql("""
				UPDATE publication SET status = 'UNKNOWN', error_code = 'TELEGRAM_RESPONSE_LOST', finished_at = :at
				WHERE status = 'ACCEPTED' AND send_started_at IS NOT NULL
				RETURNING selection_id
				""").param("at", at).query(String.class).list();
	}

	/** The latest admin resend of a selection (V2) and how many there were. */
	record Resend(int resendNo, PostState status, OffsetDateTime postedAt, TelegramFailure failure, int count) {}

	Optional<Resend> latestResend(String selectionId) {
		return jdbc.sql("""
				SELECT resend_no, status, posted_at, error_code, count(*) OVER () AS count FROM publication_resend
				WHERE selection_id = :selection ORDER BY resend_no DESC LIMIT 1
				""").param("selection", selectionId)
				.query((rs, row) -> new Resend(rs.getInt("resend_no"), PostState.valueOf(rs.getString("status")),
						rs.getObject("posted_at", OffsetDateTime.class), TelegramFailure.ofCode(rs.getString("error_code")),
						rs.getInt("count")))
				.optional();
	}

	/**
	 * Records the next resend as SENDING before its Telegram call. Empty when another resend of the selection is in
	 * flight or just took the same number.
	 */
	Optional<Integer> beginResend(String selectionId, boolean confirmedNotPosted, OffsetDateTime at) {
		try {
			return Optional.of(jdbc.sql("""
					INSERT INTO publication_resend (selection_id, resend_no, confirmed_not_posted, requested_at, status)
					SELECT :selection, COALESCE(max(resend_no), 0) + 1, :confirmed, :at, 'SENDING'
					FROM publication_resend WHERE selection_id = :selection
					RETURNING resend_no
					""").param("selection", selectionId).param("confirmed", confirmedNotPosted).param("at", at)
					.query(Integer.class).single());
		} catch (org.springframework.dao.DuplicateKeyException ex) {
			return Optional.empty();
		}
	}

	void resendPosted(String selectionId, int resendNo, long messageId, OffsetDateTime at) {
		finishResend(selectionId, resendNo, PostState.POSTED, messageId, null, at);
	}

	void resendEnded(String selectionId, int resendNo, TelegramFailure failure, OffsetDateTime at) {
		finishResend(selectionId, resendNo, PostState.of(failure), null, failure.code(), at);
	}

	/** Judges a SENDING resend once. */
	private void finishResend(String selectionId, int resendNo, PostState status, Long messageId, String errorCode,
			OffsetDateTime at) {
		requireOne(selectionId, jdbc.sql("""
				UPDATE publication_resend SET status = :status, error_code = :error, message_id = :messageId,
				       posted_at = CASE WHEN :status = 'POSTED' THEN CAST(:at AS timestamptz) END, finished_at = :at
				WHERE selection_id = :selection AND resend_no = :no AND status = 'SENDING'
				""").param("selection", selectionId).param("no", resendNo).param("status", status.name())
				.param("error", errorCode, java.sql.Types.VARCHAR).param("messageId", messageId, java.sql.Types.BIGINT)
				.param("at", at).update());
	}

	/** After a restart: a resend that was being sent may have been posted. */
	List<String> markInterruptedResendsUnknown(OffsetDateTime at) {
		return jdbc.sql("""
				UPDATE publication_resend SET status = 'UNKNOWN', error_code = 'TELEGRAM_RESPONSE_LOST', finished_at = :at
				WHERE status = 'SENDING'
				RETURNING selection_id
				""").param("at", at).query(String.class).list();
	}

	private static void requireOne(String selectionId, int updated) {
		if (updated != 1) {
			throw new IllegalStateException("Publication " + selectionId + " was not in progress");
		}
	}

	private static final String SELECT = """
			SELECT selection_id, message, status, attempts, first_attempt_at, posted_at, error_code FROM publication""";

	private Row row(ResultSet rs, int row) throws SQLException {
		return new Row(rs.getString("selection_id"), rs.getString("message"), PostState.valueOf(rs.getString("status")),
				rs.getInt("attempts"), rs.getObject("first_attempt_at", OffsetDateTime.class),
				rs.getObject("posted_at", OffsetDateTime.class), TelegramFailure.ofCode(rs.getString("error_code")));
	}
}
