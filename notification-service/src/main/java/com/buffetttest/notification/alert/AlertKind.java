package com.buffetttest.notification.alert;

import java.util.Set;

/** The admin alerts, and what the evaluation service must send with the ones it asks for (decision record §30, §49). */
enum AlertKind {

	PUBLICATION_HELD(true, Set.of("NO_RESULT_BY_CUTOFF", "NOT_PUBLISHABLE", "NOT_VERIFIED")),
	PUBLISHED_PARTIAL(false, Set.of()),
	DELIVERY_FAILED(false, Set.of()),
	/** The reason is the stage that failed. */
	EVALUATION_FAILED(true, Set.of("SMALL", "LARGE")),
	EVALUATION_FINISHED(false, Set.of()),
	RECOVERY_FINISHED(false, Set.of("ALREADY_DECIDED")),

	/** Raised by this service, never accepted from outside. */
	TELEGRAM_FAILED, TELEGRAM_UNKNOWN, PUBLISHED;

	private final boolean requested;
	private final boolean reasonRequired;
	private final Set<String> reasons;

	AlertKind() {
		this.requested = false;
		this.reasonRequired = false;
		this.reasons = Set.of();
	}

	AlertKind(boolean reasonRequired, Set<String> reasons) {
		this.requested = true;
		this.reasonRequired = reasonRequired;
		this.reasons = reasons;
	}

	/** The kind the evaluation service asks for; null for anything it may not send. */
	static AlertKind requested(Object name) {
		for (AlertKind kind : values()) {
			if (kind.requested && kind.name().equals(name)) {
				return kind;
			}
		}
		return null;
	}

	boolean accepts(Object value) {
		return value == null ? !reasonRequired : reasons.contains(value);
	}

	/** Sent without {@code occurredAt}: the time it arrives is used. */
	boolean timeOptional() {
		return this == RECOVERY_FINISHED || this == EVALUATION_FINISHED;
	}
}
