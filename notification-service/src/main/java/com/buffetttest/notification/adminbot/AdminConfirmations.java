package com.buffetttest.notification.adminbot;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * One-time codes of irreversible admin commands (V3 {@code admin_confirmation}). A code is used at most once, by the
 * user who asked for it, before it expires; using it is one SQL statement, so two {@code /confirm} of the same code
 * cannot both get the command.
 */
@Repository
class AdminConfirmations {

	/** Without 0/O and 1/I, which are easy to mistype. */
	private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
	private static final SecureRandom RANDOM = new SecureRandom();

	enum Command {
		RECOVER, RESEND, REVOKE, EVALUATE, PUBLISH, QUOTE
	}

	/** What {@code /confirm} runs. {@code target} is the Sunday, the selectionId, the reportId or the whole quote post. */
	record Pending(Command command, String target, String reason, boolean confirmedNotPosted) {}

	/** Why a code was not used, or the command it gave. */
	sealed interface Use permits Granted, Refused {}

	record Granted(Pending pending) implements Use {}

	record Refused(Reason reason) implements Use {}

	enum Reason {
		NOT_FOUND, OTHER_USER, USED, EXPIRED
	}

	private final JdbcClient jdbc;

	AdminConfirmations(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** Keeps the command under a new code that expires after {@code ttl}; returns the code. */
	String issue(Pending pending, long requestedBy, OffsetDateTime now, Duration ttl) {
		for (int attempt = 0; ; attempt++) {
			String code = newCode();
			try {
				jdbc.sql("""
						INSERT INTO admin_confirmation (code, command, target, reason, confirmed_not_posted, requested_by,
						                                requested_at, expires_at)
						VALUES (:code, :command, :target, :reason, :confirmed, :by, :now, :expires)
						""").param("code", code).param("command", pending.command().name())
						.param("target", pending.target()).param("reason", pending.reason())
						.param("confirmed", pending.confirmedNotPosted()).param("by", requestedBy).param("now", now)
						.param("expires", now.plus(ttl)).update();
				return code;
			} catch (DuplicateKeyException ex) {
				if (attempt >= 5) {
					throw ex;
				}
			}
		}
	}

	/** Uses the code for {@code userId}: granted once, then refused with the reason. */
	Use use(String code, long userId, OffsetDateTime now) {
		Optional<Pending> granted = jdbc.sql("""
				UPDATE admin_confirmation SET used_at = :now
				WHERE code = :code AND requested_by = :user AND used_at IS NULL AND expires_at > :now
				RETURNING command, target, reason, confirmed_not_posted
				""").param("now", now).param("code", code).param("user", userId)
				.query((rs, row) -> new Pending(Command.valueOf(rs.getString("command")), rs.getString("target"),
						rs.getString("reason"), rs.getBoolean("confirmed_not_posted")))
				.optional();
		if (granted.isPresent()) {
			return new Granted(granted.get());
		}
		return new Refused(jdbc.sql("""
				SELECT CASE WHEN requested_by <> :user THEN 'OTHER_USER' WHEN used_at IS NOT NULL THEN 'USED'
				            ELSE 'EXPIRED' END
				FROM admin_confirmation WHERE code = :code
				""").param("user", userId).param("code", code).query(String.class).optional().map(Reason::valueOf)
				.orElse(Reason.NOT_FOUND));
	}

	private static String newCode() {
		StringBuilder code = new StringBuilder(6);
		for (int i = 0; i < 6; i++) {
			code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
		}
		return code.toString();
	}
}
