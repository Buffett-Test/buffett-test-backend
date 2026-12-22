package com.buffetttest.data.outlook;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 업종 동향 항목. 요약하지 않고 원문 초록·발췌를 넣는다 */
final class OutlookItems {

	/** 발췌 길이(글자) */
	static final int EXCERPT = 1500;

	private OutlookItems() {}

	/** null인 summary는 넣지 않는다 */
	static Map<String, Object> item(String kind, String title, String summary, String publishedAt, String url) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("kind", kind);
		m.put("title", title);
		if (summary != null && !summary.isBlank()) {
			m.put("summary", summary);
		}
		m.put("publishedAt", publishedAt);
		m.put("url", url);
		return m;
	}

	/** 같은 문서(링크·제목)는 하나만, 최신순 */
	static List<Map<String, Object>> merge(List<Map<String, Object>> items) {
		Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
		items.forEach(it -> byKey.putIfAbsent(it.get("url") + "|" + it.get("title"), it));
		List<Map<String, Object>> out = new ArrayList<>(byKey.values());
		out.sort(Comparator.comparing((Map<String, Object> it) -> (String) it.get("publishedAt")).reversed());
		return out;
	}
}
