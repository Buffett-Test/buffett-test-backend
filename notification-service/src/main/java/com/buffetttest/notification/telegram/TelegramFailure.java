package com.buffetttest.notification.telegram;

/**
 * How a post ended without being confirmed (decision record §30 "텔레그램 결과 판정"). The code is what the records and
 * the API carry; whether the message may be on the channel follows from it.
 */
public enum TelegramFailure {

	/** 4xx: certainly not posted. */
	REJECTED,
	/** No connection, or 429, with the retries used up: certainly not posted. */
	UNAVAILABLE,
	/** Sent, but the answer was lost: may have been posted. */
	RESPONSE_LOST;

	public String code() {
		return "TELEGRAM_" + name();
	}

	public boolean mayBePosted() {
		return this == RESPONSE_LOST;
	}

	/** The failure of a recorded code; null for null. */
	public static TelegramFailure ofCode(String code) {
		return code == null ? null : valueOf(code.substring("TELEGRAM_".length()));
	}
}
