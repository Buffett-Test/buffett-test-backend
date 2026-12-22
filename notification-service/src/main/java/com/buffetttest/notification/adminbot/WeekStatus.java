package com.buffetttest.notification.adminbot;

import java.util.List;
import java.util.Map;

/**
 * What the commands judge a week by, read from {@code GET /admin/weekly/status}. The rest of that answer is only
 * shown, by {@link AdminReplies#statusText}. {@code decision} is null until the publication is decided, {@code current}
 * until there is a selection.
 */
record WeekStatus(String batchId, boolean claimed, boolean running, String decision, Selection current) {

	record Selection(String selectionId, String status, String completion, String batchResult, boolean publishable) {

		boolean completed() {
			return "COMPLETED".equals(status);
		}
	}

	static WeekStatus of(Map<String, Object> body) {
		return new WeekStatus(string(body.get("batchId")), body.get("claimedAt") != null,
				Boolean.TRUE.equals(body.get("running")),
				body.get("publication") instanceof Map<?, ?> publication ? String.valueOf(publication.get("decision")) : null,
				current(body.get("selections")));
	}

	boolean decided() {
		return decision != null;
	}

	private static Selection current(Object selections) {
		for (Object item : selections instanceof List<?> list ? list : List.of()) {
			if (item instanceof Map<?, ?> row && Boolean.TRUE.equals(row.get("current"))) {
				return new Selection(string(row.get("selectionId")), string(row.get("status")), string(row.get("completion")),
						string(row.get("batchResult")), Boolean.TRUE.equals(row.get("publishable")));
			}
		}
		return null;
	}

	private static String string(Object value) {
		return value == null ? null : value.toString();
	}
}
