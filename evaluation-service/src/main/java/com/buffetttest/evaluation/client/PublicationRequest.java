package com.buffetttest.evaluation.client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Body of {@code POST /v1/publications} to the notification service (architecture examples §3, decision of
 * 2026-12-11: the request carries the summary). Everything in it comes from the report body frozen at issuance, so the
 * channel post and the report behind its link show the same result. Per candidate: name, the one-line share summary
 * and up to two key evidence excerpts, the ones the selection reason (then the price basis) cites first. A normal
 * zero-candidate week has no link and no candidates. The notice text is added by the notification service.
 */
public final class PublicationRequest {

	static final int KEY_EVIDENCE = 2;
	private static final Pattern CITATION = Pattern.compile("\\[([^\\[\\]/\\s]+)/(E[0-9]+)\\]");

	private PublicationRequest() {}

	public static Map<String, Object> candidates(String selectionId, String reportUrl, Map<?, ?> report) {
		if (!selectionId.equals(report.get("selectionId"))) {
			throw new IllegalArgumentException("The report belongs to another selection");
		}
		List<Object> candidates = new ArrayList<>();
		for (Object item : (List<?>) report.get("candidates")) {
			Map<?, ?> candidate = (Map<?, ?>) item;
			String companyId = (String) candidate.get("companyId");
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("companyId", companyId);
			row.put("name", candidate.get("name"));
			row.put("summary", candidate.get("shareSummary"));
			row.put("keyEvidence", keyEvidence(companyId, candidate));
			candidates.add(row);
		}
		if (candidates.isEmpty()) {
			throw new IllegalArgumentException("A candidate publication needs at least one candidate");
		}
		return body(selectionId, "CANDIDATES", reportUrl, report.get("asOf"), candidates);
	}

	public static Map<String, Object> noCandidates(String selectionId, Object asOf) {
		return body(selectionId, "NO_CANDIDATES", null, asOf, List.of());
	}

	private static Map<String, Object> body(String selectionId, String kind, String reportUrl, Object asOf,
			List<Object> candidates) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("selectionId", selectionId);
		body.put("kind", kind);
		body.put("reportUrl", reportUrl);
		body.put("asOf", asOf);
		body.put("candidates", candidates);
		return body;
	}

	private static List<Object> keyEvidence(String companyId, Map<?, ?> candidate) {
		Set<String> cited = new LinkedHashSet<>();
		for (String field : List.of("selectionReason", "priceBasis")) {
			Matcher matcher = CITATION.matcher(candidate.get(field) instanceof String text ? text : "");
			while (matcher.find()) {
				if (companyId.equals(matcher.group(1))) {
					cited.add(matcher.group(2));
				}
			}
		}
		Map<Object, Map<?, ?>> evidence = new LinkedHashMap<>();
		if (candidate.get("evidence") instanceof List<?> items) {
			items.forEach(item -> evidence.put(((Map<?, ?>) item).get("id"), (Map<?, ?>) item));
		}
		List<Object> key = new ArrayList<>();
		for (String id : cited) {
			Map<?, ?> item = evidence.get(id);
			if (item != null && key.size() < KEY_EVIDENCE) {
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("id", id);
				row.put("excerpt", item.get("excerpt"));
				row.put("periodUnit", item.get("periodUnit"));
				key.add(row);
			}
		}
		return key;
	}
}
