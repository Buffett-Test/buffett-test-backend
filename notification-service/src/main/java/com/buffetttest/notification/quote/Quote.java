package com.buffetttest.notification.quote;

/** A quote ready to be sent; {@code source} names the work and its year. */
record Quote(String text, String author, String source) {

	/** The channel post. The fixed notice is left out on purpose (decision record §57). */
	String message() {
		return "오늘의 명언\n\n\"" + text + "\"\n— " + author + ", " + source;
	}
}
