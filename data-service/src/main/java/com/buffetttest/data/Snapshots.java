package com.buffetttest.data;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

// 스냅샷 스키마 1~3절: /v1/elements·/v1/valuation과 선택 절(/v1/macro·/v1/sector-outlook) 응답을 스냅샷 본문 하나로 합친다.
// 세 응답은 각자 S1부터 번호를 매기므로 versionId로 같은 출처를 합치고 번호를 다시 매긴다.
final class Snapshots {

	static final int SCHEMA_VERSION = 2;

	static final List<String> SECTION_ORDER = List.of("coreFinancials", "segments", "shareholderReturns", "businessOverview",
			"operatingTrends", "rnd", "industryChanges", "mdna", "audit", "contingencies", "sanctions", "governance", "disclosures",
			"subsequentEvents", "listedHoldings", "valuation", "priceHistory", "macroIndicators", "sectorOutlook", "companyNews");

	private Snapshots() {}

	/** optional은 선택 절 응답(절 하나씩): presence가 PRESENT일 때만 넣는다 (스키마 3절) */
	@SuppressWarnings("unchecked")
	static Map<String, Object> assemble(Map<String, Object> elements, Map<String, Object> valuation, List<Map<String, Object>> optional,
			ReportSummarizer summarizer, String createdAt) {
		List<Map<String, Object>> parts = new ArrayList<>(List.of(elements, valuation));
		for (Map<String, Object> part : optional) {
			if (part != null && ((Map<String, Object>) part.get("sections")).values().stream()
					.allMatch(s -> "PRESENT".equals(((Map<String, Object>) s).get("presence")))) {
				parts.add(part);
			}
		}

		List<Map<String, Object>> sources = new ArrayList<>();
		Map<String, String> byVersion = new HashMap<>();
		Map<String, Object> fieldSources = new LinkedHashMap<>();
		Map<String, Object> sections = new HashMap<>();
		LinkedHashSet<Object> issues = new LinkedHashSet<>();
		List<Map<String, Object>> excerpts = new ArrayList<>();
		for (Map<String, Object> part : parts) {
			Map<String, String> ids = new HashMap<>();
			for (Map<String, Object> src : (List<Map<String, Object>>) part.get("sources")) {
				String global = byVersion.computeIfAbsent((String) src.get("versionId"), v -> {
					Map<String, Object> copy = (Map<String, Object>) copy(src, Map.of(), false);
					copy.put("sourceId", "S" + (sources.size() + 1));
					sources.add(copy);
					return (String) copy.get("sourceId");
				});
				ids.put((String) src.get("sourceId"), global);
			}
			((Map<String, Object>) part.get("fieldSources")).forEach((path, list) -> fieldSources.put(path, copy(list, ids, true)));
			sections.putAll((Map<String, Object>) copy(part.get("sections"), ids, false));
			if (part.get("excerpts") != null) {
				excerpts.addAll((List<Map<String, Object>>) copy(part.get("excerpts"), ids, false));
			}
			if (part.get("issues") != null) {
				issues.addAll((List<Object>) copy(part.get("issues"), ids, false));
			}
		}

		// 서술 절(②④⑤⑥⑦⑧⑩⑪⑬⑭)과 ③⑨⑫의 보충 필드
		for (Map<String, Object> e : excerpts) {
			String name = (String) e.get("section"), field = (String) e.get("field"), presence = (String) e.get("presence");
			List<String> sourceIds = (List<String>) e.get("sourceIds");
			String text = summarizer.summarize(name, field, (List<String>) e.get("lines"));
			Map<String, Object> section = (Map<String, Object>) sections.get(name);
			if (field == null || field.equals("segmentNotes")) {
				if (section == null) {
					section = obj("evidenceId", e.get("evidenceId"), "sourceIds", new ArrayList<>(sourceIds), "presence", presence, "summary", text);
					sections.put(name, section);
				} else {
					union((List<String>) section.get("sourceIds"), sourceIds);
					if ("PRESENT".equals(presence)) {
						section.put("presence", "PRESENT");
					}
					if (text != null) {
						section.put("summary", section.get("summary") == null ? text : section.get("summary") + "\n" + text);
					}
				}
				if (name.equals("mdna")) {
					section.put("reportPeriodEnd", sources.stream().filter(s -> s.get("sourceId").equals(sourceIds.getFirst()))
							.findFirst().map(s -> s.get("periodEnd")).orElse(null));
				}
				fieldSources.put("/sections/" + name, new ArrayList<>((List<String>) section.get("sourceIds")));
			} else if (section != null && section.get(field) == null && text != null) {
				section.put(field, text);
				union((List<String>) section.get("sourceIds"), sourceIds);
				fieldSources.put("/sections/" + name + "/" + field, new ArrayList<>(sourceIds));
			}
		}

		Map<String, Object> ordered = new LinkedHashMap<>();
		SECTION_ORDER.stream().filter(sections::containsKey).forEach(k -> ordered.put(k, sections.get(k)));
		Map<String, Object> body = obj("schemaVersion", SCHEMA_VERSION, "snapshotId", null, "companyId", elements.get("companyId"),
				"asOf", valuation.get("asOf"), "priceDate", valuation.get("priceDate"), "createdAt", createdAt,
				"basis", copy(elements.get("basis"), Map.of(), false), "sources", sources, "fieldSources", fieldSources,
				"sections", ordered, "issues", new ArrayList<>(issues));
		body.put("snapshotId", SnapshotId.of(body));
		return body;
	}

	private static void union(List<String> into, List<String> add) {
		add.stream().filter(id -> !into.contains(id)).forEach(into::add);
	}

	/** 깊은 복사. sourceIds·inputSourceIds 목록(또는 idList=true인 목록)의 출처 번호는 ids로 바꾼다 */
	@SuppressWarnings("unchecked")
	private static Object copy(Object v, Map<String, String> ids, boolean idList) {
		if (v instanceof Map<?, ?> m) {
			Map<String, Object> out = new LinkedHashMap<>();
			((Map<String, Object>) m).forEach((k, x) -> out.put(k, copy(x, ids, k.equals("sourceIds") || k.equals("inputSourceIds"))));
			return out;
		}
		if (v instanceof List<?> list) {
			List<Object> out = new ArrayList<>();
			for (Object x : list) {
				if (idList) {
					String id = ids.get((String) x);
					if (id == null) {
						throw new IllegalStateException("출처 목록에 없는 ID: " + x);
					}
					out.add(id);
				} else {
					out.add(copy(x, ids, false));
				}
			}
			return out;
		}
		return v;
	}

	private static Map<String, Object> obj(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}
}
