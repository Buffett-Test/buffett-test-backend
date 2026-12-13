package com.buffetttest.notification;

/** A request the API refuses, answered as {@code {"error": code}} with the HTTP status (decision record §30). */
final class PublicationRejected extends RuntimeException {

	private final String code;
	private final int status;

	private PublicationRejected(String code, int status, String detail) {
		super(code + (detail == null ? "" : ": " + detail));
		this.code = code;
		this.status = status;
	}

	static PublicationRejected invalid(String detail) {
		return new PublicationRejected("INVALID_PUBLICATION", 400, detail);
	}

	static PublicationRejected invalidAlert(String detail) {
		return new PublicationRejected("INVALID_ALERT", 400, detail);
	}

	static PublicationRejected notFound() {
		return new PublicationRejected("PUBLICATION_NOT_FOUND", 404, null);
	}

	static PublicationRejected conflict() {
		return new PublicationRejected("PUBLICATION_CONFLICT", 409, null);
	}

	String code() {
		return code;
	}

	int status() {
		return status;
	}
}
