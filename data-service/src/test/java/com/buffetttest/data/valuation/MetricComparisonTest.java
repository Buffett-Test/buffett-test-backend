package com.buffetttest.data.valuation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class MetricComparisonTest {

	static Map<String, Object> metric(String name, Double value, String period) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("name", name);
		m.put("value", value);
		m.put("period", period);
		m.put("unit", name.equals("ROE") ? "RATIO" : "MULTIPLE");
		return m;
	}

	static MetricComparison.Peer peer(String code, String market, String sector, Double per) {
		return new MetricComparison.Peer(code, market, sector, List.of(metric("PER", per, "FY2025"), metric("ROE", 0.1, "FY2025")));
	}

	@Test
	void 시장과_섹터_중앙값은_본인을_빼고_음수와_산출_불가를_뺀다() {
		List<MetricComparison.Peer> peers = new ArrayList<>(List.of(peer("A", "KOSPI", "반도체", 12.0)));
		double[] semis = {10, 11, 13, 14, 15, -3};
		for (int i = 0; i < semis.length; i++) {
			peers.add(peer("S" + i, "KOSPI", "반도체", semis[i]));
		}
		peers.add(peer("N1", "KOSPI", "은행", null));
		peers.add(peer("K1", "KOSDAQ", "반도체", 99.0));

		List<Map<String, Object>> got = MetricComparison.compare("A", peers);
		Map<String, Object> per = got.getFirst();
		assertEquals("PER", per.get("name"));
		assertEquals("FY2025", per.get("period"));
		assertEquals("MULTIPLE", per.get("unit"));
		assertEquals("MEDIAN", per.get("statistic"));
		// 코스피 본인 제외: 10 11 13 14 15 (음수·null 제외) → 13
		assertEquals(Map.of("label", "코스피", "value", new BigDecimal("13"), "count", 5), per.get("market"));
		// 섹터: 코스피·코스닥 구분 없이 같은 1위 라벨, 본인 제외 10 11 13 14 15 99 → (13+14)/2
		assertEquals(Map.of("label", "반도체", "value", new BigDecimal("13.5"), "count", 6), per.get("sector"));
	}

	@Test
	void 섹터는_값이_있는_기업이_5개_미만이거나_기타면_없다() {
		List<MetricComparison.Peer> peers = new ArrayList<>(List.of(peer("A", "KOSPI", "조선", 8.0)));
		for (int i = 0; i < 4; i++) {
			peers.add(peer("S" + i, "KOSPI", "조선", 10.0 + i));
		}
		peers.add(peer("S9", "KOSPI", "조선", null));
		assertNull(MetricComparison.compare("A", peers).getFirst().get("sector"));

		List<MetricComparison.Peer> etc = new ArrayList<>(List.of(peer("A", "KOSPI", "기타", 8.0)));
		for (int i = 0; i < 6; i++) {
			etc.add(peer("S" + i, "KOSPI", "기타", 10.0 + i));
		}
		assertNull(MetricComparison.compare("A", etc).getFirst().get("sector"));
	}

	@Test
	void 중앙값은_소수_여섯째_자리로_자른다() {
		List<MetricComparison.Peer> peers = List.of(peer("A", "KOSPI", "반도체", 1.0), peer("B", "KOSPI", "반도체", 1.2046366),
				peer("C", "KOSPI", "반도체", 1.2046368));
		@SuppressWarnings("unchecked")
		Map<String, Object> market = (Map<String, Object>) MetricComparison.compare("A", peers).getFirst().get("market");
		assertEquals("1.204637", market.get("value").toString());
	}

	@Test
	void 기간이_다른_기업과_기업_값이_없는_지표는_비교하지_않는다() {
		List<MetricComparison.Peer> peers = new ArrayList<>(List.of(new MetricComparison.Peer("A", "KOSPI", "반도체",
				List.of(metric("PER", 12.0, "FY2025"), metric("PBR", null, null)))));
		peers.add(new MetricComparison.Peer("B", "KOSPI", "반도체", List.of(metric("PER", 5.0, "FY2024"), metric("PBR", 1.0, "FY2025"))));
		peers.add(new MetricComparison.Peer("C", "KOSPI", "반도체", List.of(metric("PER", 9.0, "FY2025"))));
		List<Map<String, Object>> got = MetricComparison.compare("A", peers);
		assertEquals(List.of("PER"), got.stream().map(x -> x.get("name")).toList(), "기업 값이 없는 PBR은 뺀다");
		assertEquals(Map.of("label", "코스피", "value", new BigDecimal("9"), "count", 1), got.getFirst().get("market"), "FY2024 PER은 섞지 않는다");
	}
}
