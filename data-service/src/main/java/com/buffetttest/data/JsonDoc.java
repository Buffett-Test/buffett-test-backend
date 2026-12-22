package com.buffetttest.data;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 스냅샷·응답 JSON 문서 만들기 */
public final class JsonDoc {

	private JsonDoc() {}

	/** null 값을 허용하는 순서 있는 맵 */
	public static Map<String, Object> obj(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	/** 스냅샷 절의 머리: 근거 번호, 출처, 값이 있는지 */
	public static Map<String, Object> head(String evidenceId, List<String> sourceIds, String presence) {
		return obj("evidenceId", evidenceId, "sourceIds", sourceIds, "presence", presence);
	}
}
