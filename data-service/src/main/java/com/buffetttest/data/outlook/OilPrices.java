package com.buffetttest.data.outlook;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 미국 EIA 유가: 모든 섹터 공통. 키가 없으면 건너뛴다 */
final class OilPrices implements OutlookSource {

	private static final Map<String, String> OIL = Map.of("RWTC", "WTI", "RBRTE", "브렌트");

	private final JsonMapper json;
	private final String key;

	OilPrices(JsonMapper json, String key) {
		this.json = json;
		this.key = key;
	}

	@Override
	public List<OutlookQuery> queries(Sector sector, Window w) {
		if (key.isBlank()) {
			return List.of();
		}
		String request = "https://api.eia.gov/v2/petroleum/pri/spt/data/?frequency=weekly&data%5B0%5D=value"
				+ "&facets%5Bseries%5D%5B%5D=RWTC&facets%5Bseries%5D%5B%5D=RBRTE&sort%5B0%5D%5Bcolumn%5D=period&sort%5B0%5D%5Bdirection%5D=desc"
				+ "&length=10&end=" + w.to();
		return List.of(new OutlookQuery("EIA_PRICE", OutlookCall.of(request).url(request + "&api_key=" + key),
				body -> oil(json.readTree(body), w), 8)); // 기간의 끝(금)에서 다음 주 수요일 공개, 토요일부터 쓴다
	}

	/** EIA 주간 현물가. 계열마다 asOf 전 최신 주와 전주 대비 변화율 */
	static List<Map<String, Object>> oil(JsonNode body, Window w) {
		Map<String, TreeMap<String, BigDecimal>> bySeries = new LinkedHashMap<>();
		OIL.keySet().stream().sorted(Comparator.reverseOrder()).forEach(s -> bySeries.put(s, new TreeMap<>())); // RWTC, RBRTE 순
		for (JsonNode d : body.path("response").path("data")) {
			String period = d.path("period").asString("");
			// 주간 현물가는 다음 주 수요일에 공개되므로 마감(토) 시점에 확실히 공개된 것은 8일 전 주까지
			if (OIL.containsKey(d.path("series").asString("")) && period.compareTo(w.from()) < 0) {
				bySeries.get(d.path("series").asString("")).put(period, new BigDecimal(d.path("value").asString()));
			}
		}
		List<Map<String, Object>> out = new ArrayList<>();
		bySeries.forEach((series, points) -> {
			if (points.size() < 2) {
				return;
			}
			var last = points.lastEntry();
			BigDecimal prev = points.lowerEntry(last.getKey()).getValue();
			BigDecimal pct = last.getValue().subtract(prev).multiply(BigDecimal.valueOf(100)).divide(prev, 1, RoundingMode.HALF_UP);
			out.add(OutlookItems.item("EIA_PRICE", OIL.get(series) + " 현물 주간 평균 " + last.getValue().setScale(1, RoundingMode.HALF_UP) + "달러/배럴 (전주 대비 "
					+ pct + "%)", null, last.getKey(), "https://www.eia.gov/dnav/pet/pet_pri_spt_s1_w.htm"));
		});
		return out;
	}
}
