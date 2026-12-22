package com.buffetttest.data.snapshot;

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
	static Map<String, Object> assemble(Map<String, Object> elements, Map<String, Object> valuation, List<Map<String, Object>> optional,
			ReportSummarizer summarizer, String createdAt) {
		Merge merge = new Merge();
		for (Map<String, Object> part : parts(elements, valuation, optional)) {
			merge.add(part);
		}
		merge.summarizeExcerpts(summarizer);
		return merge.body(elements, valuation, createdAt);
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> parts(Map<String, Object> elements, Map<String, Object> valuation,
			List<Map<String, Object>> optional) {
		List<Map<String, Object>> parts = new ArrayList<>(List.of(elements, valuation));
		for (Map<String, Object> part : optional) {
			if (part != null && ((Map<String, Object>) part.get("sections")).values().stream()
					.allMatch(s -> "PRESENT".equals(((Map<String, Object>) s).get("presence")))) {
				parts.add(part);
			}
		}
		return parts;
	}

	/** 응답들을 합치는 중의 출처·절·정정본 기록. 출처 번호는 합친 순서대로 다시 매긴다 */
	@SuppressWarnings("unchecked")
	private static final class Merge {

		private final List<Map<String, Object>> sources = new ArrayList<>();
		private final Map<String, String> byVersion = new HashMap<>();
		private final Map<String, Object> fieldSources = new LinkedHashMap<>();
		private final Map<String, Object> sections = new HashMap<>();
		private final LinkedHashSet<Object> issues = new LinkedHashSet<>();
		private final List<Map<String, Object>> excerpts = new ArrayList<>();

		void add(Map<String, Object> part) {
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

		/** 서술 절(②④⑤⑥⑦⑧⑩⑪⑬⑭)과 ③⑨⑫의 보충 필드 */
		void summarizeExcerpts(ReportSummarizer summarizer) {
			for (Map<String, Object> e : excerpts) {
				String name = (String) e.get("section"), field = (String) e.get("field");
				List<String> sourceIds = (List<String>) e.get("sourceIds");
				String text = summarizer.summarize(name, field, (List<String>) e.get("lines"));
				if (field == null || field.equals("segmentNotes")) {
					narrative(e, name, sourceIds, text);
				} else {
					supplement(name, field, sourceIds, text);
				}
			}
		}

		/** 서술 절: 없으면 만들고, 있으면(②의 두 발췌) 요약을 잇는다 */
		private void narrative(Map<String, Object> e, String name, List<String> sourceIds, String text) {
			String presence = (String) e.get("presence");
			Map<String, Object> section = (Map<String, Object>) sections.get(name);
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
		}

		/** ③⑨⑫의 원문 보충: API 값이 비어 있을 때만 채운다 */
		private void supplement(String name, String field, List<String> sourceIds, String text) {
			Map<String, Object> section = (Map<String, Object>) sections.get(name);
			if (section != null && section.get(field) == null && text != null) {
				section.put(field, text);
				union((List<String>) section.get("sourceIds"), sourceIds);
				fieldSources.put("/sections/" + name + "/" + field, new ArrayList<>(sourceIds));
			}
		}

		Map<String, Object> body(Map<String, Object> elements, Map<String, Object> valuation, String createdAt) {
			Map<String, Object> ordered = new LinkedHashMap<>();
			SECTION_ORDER.stream().filter(sections::containsKey).forEach(k -> ordered.put(k, sections.get(k)));
			Map<String, Object> body = obj("schemaVersion", SCHEMA_VERSION, "snapshotId", null, "companyId", elements.get("companyId"),
					"asOf", valuation.get("asOf"), "priceDate", valuation.get("priceDate"), "createdAt", createdAt,
					"basis", copy(elements.get("basis"), Map.of(), false), "sources", sources, "fieldSources", fieldSources,
					"sections", ordered, "issues", new ArrayList<>(issues));
			body.put("snapshotId", SnapshotId.of(body));
			return body;
		}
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
