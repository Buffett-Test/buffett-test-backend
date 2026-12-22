package com.buffetttest.notification;

/** A request a notification-service API refuses (publication, resend or admin alert), answered as {@code {"error": code}} with the HTTP status (decision record §30). */
public final class RequestRejected extends RuntimeException {

	private final String code;
	private final int status;

	private RequestRejected(String code, int status, String detail) {
		super(code + (detail == null ? "" : ": " + detail));
		this.code = code;
		this.status = status;
	}

	public static RequestRejected invalid(String detail) {
		return new RequestRejected("INVALID_PUBLICATION", 400, detail);
	}

	public static RequestRejected invalidAlert(String detail) {
		return new RequestRejected("INVALID_ALERT", 400, detail);
	}

	public static RequestRejected notFound() {
		return new RequestRejected("PUBLICATION_NOT_FOUND", 404, null);
	}

	public static RequestRejected conflict() {
		return new RequestRejected("PUBLICATION_CONFLICT", 409, null);
	}

	public static RequestRejected alreadyPosted() {
		return new RequestRejected("ALREADY_POSTED", 409, null);
	}

	public static RequestRejected confirmationRequired() {
		return new RequestRejected("CONFIRMATION_REQUIRED", 409, null);
	}

	public static RequestRejected inProgress() {
		return new RequestRejected("PUBLICATION_IN_PROGRESS", 409, null);
	}

	public static RequestRejected telegramNotConfigured() {
		return new RequestRejected("TELEGRAM_NOT_CONFIGURED", 503, null);
	}

	public String code() {
		return code;
	}

	public int status() {
		return status;
	}
}
