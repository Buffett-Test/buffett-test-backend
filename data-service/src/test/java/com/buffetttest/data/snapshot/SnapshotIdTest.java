package com.buffetttest.data.snapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

class SnapshotIdTest {

	static Map<String, Object> example() throws Exception {
		JsonMapper json = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
		try (InputStream in = SnapshotIdTest.class.getResourceAsStream("/snapshot-response.json")) {
			@SuppressWarnings("unchecked")
			Map<String, Object> body = json.readValue(in, LinkedHashMap.class);
			return body;
		}
	}

	@Test
	void 아키텍처_예시_스냅샷의_ID를_그대로_만든다() throws Exception {
		Map<String, Object> body = example();
		assertEquals(body.get("snapshotId"), SnapshotId.of(body));
	}

	@Test
	void 생성_시각과_기존_ID는_해시에_넣지_않고_키_순서도_무관하다() throws Exception {
		Map<String, Object> body = example();
		String id = SnapshotId.of(body);
		Map<String, Object> other = new LinkedHashMap<>();
		List<String> keys = Arrays.asList(body.keySet().toArray(String[]::new));
		java.util.Collections.reverse(keys);
		keys.forEach(k -> other.put(k, body.get(k)));
		other.put("createdAt", "2026-12-19T10:00:00+09:00");
		other.put("snapshotId", "SN-anything");
		assertEquals(id, SnapshotId.of(other));
		other.put("priceDate", "2026-12-11");
		assertEquals(false, id.equals(SnapshotId.of(other)));
	}

	@Test
	void 숫자는_지수_없이_끝자리_0을_지우고_0은_0으로() {
		assertEquals("[1.5,0,0,1000,-0.25,12345678901234567890,3]", SnapshotId.canonical(List.of(
				new BigDecimal("1.50"), new BigDecimal("0.000"), 0.0, new BigDecimal("1E+3"),
				-0.25, new java.math.BigInteger("12345678901234567890"), 3L)));
	}

	@Test
	void 문자열은_따옴표_역슬래시_제어문자만_이스케이프한다() {
		assertEquals("\"a\\\"b\\\\c\\n\\t\\u0001\\u001f/한글 \"",
				SnapshotId.canonical("a\"b\\c\n\t\u0001\u001f/한글 "));
	}

	@Test
	void 키는_유니코드_코드_포인트_순서로_정렬한다() {
		// UTF-16 단위 비교라면 이모지(U+1F600, D83D…)가 U+FF61보다 앞선다
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("😀", 1);
		m.put("｡", 2);
		m.put("b", null);
		m.put("a", List.of(true, false));
		assertEquals("{\"a\":[true,false],\"b\":null,\"｡\":2,\"😀\":1}", SnapshotId.canonical(m));
	}
}
