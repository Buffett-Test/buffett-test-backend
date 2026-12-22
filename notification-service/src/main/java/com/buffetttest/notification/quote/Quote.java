package com.buffetttest.notification.quote;

/**
 * A sentence ready to be sent: the author's own words when {@code quoted}, else our paraphrase of the passage.
 * {@code source} names the work and its year; {@code url} may be missing.
 */
record Quote(String text, boolean quoted, String author, String source, String url) {

	/**
	 * The channel post. A paraphrase says that it is one and never carries quotation marks. The fixed notice is left out
	 * on purpose (decision record §57).
	 */
	String message() {
		if (quoted) {
			return "오늘의 명언\n\n\"" + text + "\"\n— " + author + ", " + source;
		}
		return "오늘의 투자 한마디\n\n" + text + "\n\n" + author + ", " + source + "의 내용을 풀어 씀"
				+ (url == null ? "" : "\n원문: " + url);
	}
}
