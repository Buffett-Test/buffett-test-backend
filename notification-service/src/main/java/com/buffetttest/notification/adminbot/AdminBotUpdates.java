package com.buffetttest.notification.adminbot;

import java.time.OffsetDateTime;
import java.util.OptionalLong;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The Telegram updates the admin bot has taken (V3 {@code admin_update}): written once, never changed or deleted. */
@Repository
class AdminBotUpdates {

	enum Outcome {
		ACCEPTED, IGNORED, STALE
	}

	private final JdbcClient jdbc;

	AdminBotUpdates(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** The largest update taken so far; the next getUpdates starts after it. */
	OptionalLong lastUpdateId() {
		return jdbc.sql("SELECT update_id FROM admin_update ORDER BY update_id DESC LIMIT 1").query(Long.class).optional()
				.map(OptionalLong::of).orElse(OptionalLong.empty());
	}

	/** Records the update unless it was taken before; true only for the call that recorded it. */
	boolean take(long updateId, Outcome outcome, OffsetDateTime at) {
		return jdbc.sql("""
				INSERT INTO admin_update (update_id, received_at, outcome) VALUES (:id, :at, :outcome)
				ON CONFLICT (update_id) DO NOTHING
				""").param("id", updateId).param("at", at).param("outcome", outcome.name()).update() == 1;
	}
}
