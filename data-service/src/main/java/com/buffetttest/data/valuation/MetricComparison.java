package com.buffetttest.data.valuation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import com.buffetttest.data.krx.PriceHistory;


/**
 * 리포트 당시 지표의 시장·섹터 중앙값(결정 기록 41절, 웹 화면 설계 4-2절). 비교 대상은 본인을 뺀 현재 구성종목이고,
 * 기업 값과 같은 기간의 값 중 음수·산출 불가를 뺀다. 섹터는 32절 섹터(1위 라벨)이고 값이 있는 기업이 5개 미만이거나 "기타"면 없다
 */
final class MetricComparison {

	static final List<String> NAMES = List.of("PER", "PBR", "ROE", "FCF_YIELD");
	private static final int MIN_SECTOR = 5;
	private static final Map<String, String> MARKET = Map.of("KOSPI", "코스피", "KOSDAQ", "코스닥");

	/** annualMetrics: valuation 절의 annualMetrics(name·value·period·unit) */
	record Peer(String stockCode, String market, String sector, List<Map<String, Object>> annualMetrics) {}

	private MetricComparison() {}

	static List<Map<String, Object>> compare(String stockCode, List<Peer> peers) {
		Peer self = peers.stream().filter(p -> p.stockCode().equals(stockCode)).findFirst()
				.orElseThrow(() -> new IllegalArgumentException("구성종목 아님: " + stockCode));
		List<Peer> others = peers.stream().filter(p -> p != self).toList();
		List<Map<String, Object>> out = new ArrayList<>();
		for (String name : NAMES) {
			Map<String, Object> mine = metric(self, name);
			if (mine == null || mine.get("value") == null) {
				continue;
			}
			Object period = mine.get("period");
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("name", name);
			row.put("period", period);
			row.put("unit", mine.get("unit"));
			row.put("statistic", "MEDIAN");
			row.put("market", stat(MARKET.getOrDefault(self.market(), self.market()),
					values(others.stream().filter(p -> Objects.equals(p.market(), self.market())).toList(), name, period), 1));
			boolean hasSector = self.sector() != null && !self.sector().equals("기타");
			row.put("sector", hasSector ? stat(self.sector(),
					values(others.stream().filter(p -> self.sector().equals(p.sector())).toList(), name, period), MIN_SECTOR) : null);
			out.add(row);
		}
		return out;
	}

	private static Map<String, Object> metric(Peer p, String name) {
		return p.annualMetrics().stream().filter(m -> name.equals(m.get("name"))).findFirst().orElse(null);
	}

	private static List<Double> values(List<Peer> group, String name, Object period) {
		List<Double> out = new ArrayList<>();
		for (Peer p : group) {
			Map<String, Object> m = metric(p, name);
			if (m != null && m.get("value") instanceof Number v && v.doubleValue() >= 0 && Objects.equals(m.get("period"), period)) {
				out.add(v.doubleValue());
			}
		}
		return out;
	}

	private static Map<String, Object> stat(String label, List<Double> values, int min) {
		if (values.size() < min) {
			return null;
		}
		List<Double> s = values.stream().sorted().toList();
		int n = s.size();
		double median = n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
		return Map.of("label", label, "value", PriceHistory.ratio(median), "count", n);
	}
}
