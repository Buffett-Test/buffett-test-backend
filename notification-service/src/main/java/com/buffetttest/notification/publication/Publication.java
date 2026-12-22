package com.buffetttest.notification.publication;

import java.net.URI;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.buffetttest.notification.RequestRejected;

/**
 * A checked publication request (architecture examples §3, decision record §28·§30). {@code CANDIDATES} carries 1~3
 * candidates and the report link; {@code NO_CANDIDATES} (a normal zero-candidate week) carries neither. Anything else
 * is {@code 400 INVALID_PUBLICATION}.
 */
record Publication(String selectionId, Kind kind, String reportUrl, OffsetDateTime asOf, List<Candidate> candidates) {

	static final int MAX_CANDIDATES = 3;
	static final int MAX_KEY_EVIDENCE = 2;

	enum Kind {
		CANDIDATES, NO_CANDIDATES
	}

	record Candidate(String companyId, String name, String summary, List<Evidence> keyEvidence) {}

	record Evidence(String id, String excerpt, String periodUnit) {}

	Publication {
		candidates = List.copyOf(candidates);
	}

	static Publication parse(Map<?, ?> body) {
		if (body == null) {
			throw RequestRejected.invalid("no body");
		}
		String selectionId = text(body.get("selectionId"), "selectionId");
		Kind kind;
		try {
			kind = Kind.valueOf(String.valueOf(body.get("kind")));
		} catch (IllegalArgumentException ex) {
			throw RequestRejected.invalid("kind");
		}
		OffsetDateTime asOf;
		try {
			asOf = OffsetDateTime.parse(text(body.get("asOf"), "asOf"));
		} catch (DateTimeParseException ex) {
			throw RequestRejected.invalid("asOf");
		}
		if (!(body.get("candidates") instanceof List<?> rows)) {
			throw RequestRejected.invalid("candidates");
		}
		List<Candidate> candidates = new ArrayList<>();
		Set<String> companies = new HashSet<>();
		for (Object row : rows) {
			Candidate candidate = candidate(row);
			if (!companies.add(candidate.companyId())) {
				throw RequestRejected.invalid("duplicate candidate");
			}
			candidates.add(candidate);
		}
		Object reportUrl = body.get("reportUrl");
		if (kind == Kind.CANDIDATES) {
			if (candidates.isEmpty() || candidates.size() > MAX_CANDIDATES || !link(reportUrl)) {
				throw RequestRejected.invalid("CANDIDATES needs 1~3 candidates and a report link");
			}
		} else if (!candidates.isEmpty() || reportUrl != null) {
			throw RequestRejected.invalid("NO_CANDIDATES has no candidates and no link");
		}
		return new Publication(selectionId, kind, (String) reportUrl, asOf, candidates);
	}

	private static Candidate candidate(Object value) {
		if (!(value instanceof Map<?, ?> row) || !(row.get("keyEvidence") instanceof List<?> items)
				|| items.size() > MAX_KEY_EVIDENCE) {
			throw RequestRejected.invalid("candidate");
		}
		List<Evidence> evidence = new ArrayList<>();
		for (Object item : items) {
			if (!(item instanceof Map<?, ?> fields) || !(fields.get("periodUnit") == null
					|| fields.get("periodUnit") instanceof String)) {
				throw RequestRejected.invalid("keyEvidence");
			}
			evidence.add(new Evidence(text(fields.get("id"), "evidence id"), text(fields.get("excerpt"), "excerpt"),
					(String) fields.get("periodUnit")));
		}
		return new Candidate(text(row.get("companyId"), "companyId"), text(row.get("name"), "name"),
				text(row.get("summary"), "summary"), evidence);
	}

	private static boolean link(Object value) {
		if (!(value instanceof String url) || url.isBlank()) {
			return false;
		}
		try {
			URI uri = new URI(url);
			return ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) && uri.getHost() != null;
		} catch (java.net.URISyntaxException ex) {
			return false;
		}
	}

	private static String text(Object value, String field) {
		if (!(value instanceof String text) || text.isBlank()) {
			throw RequestRejected.invalid(field);
		}
		return text;
	}
}
