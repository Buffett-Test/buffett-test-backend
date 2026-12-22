package com.buffetttest.evaluation.report;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The user-facing body of a private report, built once from a verified publishable selection and frozen with its token
 * (decision record §27 "비공개 리포트", system structure §4-4, EvaluationEngine API §3).
 * <p>Fields are copied by name; anything not listed here never reaches a reader. Per candidate: the Large
 * explanation, the verified Small reasoning it rests on, the four common metrics, the evidence excerpts and the
 * snapshot sources behind them, and the market-relative chart at the snapshot price date (A05 §4-1) when the data
 * service has one. Left out: the internal value range and conditional outlook (expected returns), the
 * price grade, comparability and time status, condition checks, counts and verdicts of other companies, run and
 * model data, and snapshot paths. Companies that were not selected do not appear.
 */
final class ReportBody {

	private static final List<String> CANDIDATE_TEXT = List.of("selectionReason", "priceBasis", "businessBasis",
			"keyRisks", "nextChecks", "shareSummary");
	private static final List<String> VALUATION_TEXT = List.of("method", "priceRationale", "assumptionImpact");
	private static final List<String> THESIS_TEXT = List.of("businessAndEarnings", "financesAndCashFlow", "hypothesis",
			"counterEvidence", "nextChecks", "withdrawalConditions");
	private static final List<String> METRIC_FIELDS = List.of("name", "value", "period", "unit", "scope", "valueType",
			"method");
	private static final List<String> EVIDENCE_TEXT = List.of("id", "source", "availability", "periodUnit", "excerpt");
	private static final List<String> SOURCE_FIELDS = List.of("sourceId", "kind", "url", "reportType", "periodEnd",
			"publishedAt", "observationDate");
	private static final List<String> CHART_FIELDS = List.of("baseline", "market", "sector", "from", "to");
	private static final List<String> CHART_POINT_FIELDS = List.of("date", "stock", "sector");
	private static final String CHART_BASELINE = "시장 평균";

	private ReportBody() {}

	/**
	 * @param result the verified publishable Large result
	 * @param request the selection request it answered, holding the verified Small documents
	 * @param snapshots the pinned snapshot by ID
	 * @param names company names by ID; a missing name is left out
	 * @param charts the relative chart by company ID and snapshot price date (YYYYMMDD); null when there is none
	 */
	static Map<String, Object> build(String batchId, Map<?, ?> result, Map<?, ?> request,
			Function<String, Map<String, Object>> snapshots, Map<String, String> names,
			BiFunction<String, String, Map<String, Object>> charts) {
		Map<String, Map<?, ?>> entries = new LinkedHashMap<>();
		if (request.get("entries") instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> entry && entry.get("companyId") instanceof String companyId) {
					entries.put(companyId, entry);
				}
			}
		}
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("batchId", batchId);
		body.put("selectionId", result.get("selectionId"));
		body.put("asOf", request.get("meta") instanceof Map<?, ?> meta ? meta.get("asOf") : null);
		body.put("summary", text(result.get("summaryReason")));
		List<Object> candidates = new ArrayList<>();
		for (Object item : (List<?>) result.get("candidates")) {
			Map<?, ?> row = (Map<?, ?>) item;
			String companyId = (String) row.get("companyId");
			Map<?, ?> entry = entries.get(companyId);
			if (entry == null || !(entry.get("evaluation") instanceof Map<?, ?> evaluation)) {
				throw new IllegalArgumentException("Candidate " + companyId + " has no verified Small document");
			}
			Map<String, Object> candidate = new LinkedHashMap<>();
			candidate.put("companyId", companyId);
			candidate.put("name", names.get(companyId));
			CANDIDATE_TEXT.forEach(field -> candidate.put(field, text(row.get(field))));

			Map<String, Object> reasoning = new LinkedHashMap<>();
			Map<?, ?> valuation = map(evaluation.get("valuation"));
			VALUATION_TEXT.forEach(field -> reasoning.put(field, text(valuation.get(field))));
			Map<?, ?> thesis = map(evaluation.get("thesis"));
			THESIS_TEXT.forEach(field -> reasoning.put(field, text(thesis.get(field))));
			candidate.put("evaluation", reasoning);

			candidate.put("metrics", list(evaluation.get("metrics")).stream().map(metric -> copy(metric, METRIC_FIELDS))
					.toList());

			Set<Object> cited = new LinkedHashSet<>();
			List<Object> evidence = new ArrayList<>();
			for (Map<?, ?> evidenceItem : list(evaluation.get("evidence"))) {
				Map<String, Object> copied = new LinkedHashMap<>();
				EVIDENCE_TEXT.forEach(field -> copied.put(field, text(evidenceItem.get(field))));
				Set<Object> sourceIds = new LinkedHashSet<>();
				list(evidenceItem.get("references")).forEach(ref -> sourceIds.add(ref.get("sourceId")));
				copied.put("sourceIds", List.copyOf(sourceIds));
				cited.addAll(sourceIds);
				evidence.add(copied);
			}
			candidate.put("evidence", evidence);
			Map<String, Object> snapshot = snapshots.apply((String) entry.get("expectedSnapshotId"));
			candidate.put("sources", sources(snapshot, cited));
			Map<String, Object> chart = snapshot.get("priceDate") instanceof String priceDate
					? chart(charts.apply(companyId, priceDate.replace("-", ""))) : null;
			if (chart != null) {
				candidate.put("relativeChart", chart);
			}
			candidates.add(candidate);
		}
		body.put("candidates", candidates);
		return body;
	}

	/** The cited sources and, for a derived one, the sources it was computed from, in snapshot order. */
	private static List<Object> sources(Map<String, Object> snapshot, Set<Object> cited) {
		Map<Object, Map<?, ?>> byId = new LinkedHashMap<>();
		list(snapshot.get("sources")).forEach(source -> byId.putIfAbsent(source.get("sourceId"), source));
		Set<Object> wanted = new LinkedHashSet<>();
		List<Object> pending = new ArrayList<>(cited);
		while (!pending.isEmpty()) {
			Object id = pending.removeFirst();
			if (byId.containsKey(id) && wanted.add(id) && byId.get(id).get("inputSourceIds") instanceof List<?> inputs) {
				pending.addAll(inputs);
			}
		}
		List<Object> out = new ArrayList<>();
		byId.forEach((id, source) -> {
			if (wanted.contains(id)) {
				Map<String, Object> copied = copy(source, SOURCE_FIELDS);
				copied.put("availableBy", map(source.get("availability")).get("availableBy"));
				if (source.get("inputSourceIds") instanceof List<?> inputs) {
					copied.put("inputSourceIds", List.copyOf(inputs));
				}
				out.add(copied);
			}
		});
		return out;
	}

	/**
	 * The chart's named fields and, per point, only the relative values; null for a chart that is missing or not
	 * measured against the market average.
	 */
	private static Map<String, Object> chart(Map<String, Object> chart) {
		if (chart == null || !CHART_BASELINE.equals(chart.get("baseline")) || !(chart.get("points") instanceof List<?>)) {
			return null;
		}
		Map<String, Object> copied = copy(chart, CHART_FIELDS);
		copied.put("points", list(chart.get("points")).stream().map(point -> copy(point, CHART_POINT_FIELDS)
				.entrySet().stream().filter(field -> field.getValue() != null)
				.collect(LinkedHashMap<String, Object>::new, (map, field) -> map.put(field.getKey(), field.getValue()),
						Map::putAll))
				.toList());
		return copied;
	}

	/** Scalar fields only, so no nested internal structure is carried along. */
	private static Map<String, Object> copy(Map<?, ?> source, List<String> fields) {
		Map<String, Object> copied = new LinkedHashMap<>();
		for (String field : fields) {
			Object value = source.get(field);
			if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) {
				copied.put(field, value);
			}
		}
		return copied;
	}

	private static String text(Object value) {
		return value instanceof String text ? text : null;
	}

	private static Map<?, ?> map(Object value) {
		return value instanceof Map<?, ?> map ? map : Map.of();
	}

	private static List<Map<?, ?>> list(Object value) {
		List<Map<?, ?>> maps = new ArrayList<>();
		if (value instanceof List<?> items) {
			for (Object item : items) {
				if (item instanceof Map<?, ?> map) {
					maps.add(map);
				}
			}
		}
		return maps;
	}
}
