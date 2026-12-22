package com.buffetttest.data.company;

import static com.buffetttest.data.dart.Elements.obj;
import static com.buffetttest.data.krx.PriceHistory.ratio;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 공개 영역 기업별 수집 데이터(웹 화면 설계 3-4·5-2): ①③⑨⑫. DART 공시만 담고 판단·KRX 자료는 넣지 않는다 */
final class PublicCompany {

	private PublicCompany() {}

	/** elements는 ElementsService.elements(…, false) 결과, company는 구성종목의 name·market */
	@SuppressWarnings("unchecked")
	static Map<String, Object> of(Map<String, Object> elements, Map<String, Object> company) {
		Map<String, Object> sections = (Map<String, Object>) elements.get("sections");
		List<Map<String, Object>> rows = (List<Map<String, Object>>) ((Map<String, Object>) sections.get("coreFinancials")).get("rows");
		List<Map<String, Object>> sources = ((List<Map<String, Object>>) elements.get("sources")).stream()
				.map(s -> obj("sourceId", s.get("sourceId"), "reportType", s.get("reportType"), "periodEnd", s.get("periodEnd"),
						"publishedAt", s.get("publishedAt"), "url", s.get("url")))
				.toList();
		return obj("stockCode", elements.get("companyId"), "name", company.get("name"), "market", company.get("market"),
				"baseDate", elements.get("baseDate"), "basis", elements.get("basis"), "sources", sources,
				"coreFinancials", obj("rows", rows), "ratios", ratios(rows),
				"shareholderReturns", without((Map<String, Object>) sections.get("shareholderReturns")),
				"audit", without((Map<String, Object>) sections.get("audit")),
				"governance", without((Map<String, Object>) sections.get("governance")));
	}

	/** 스냅샷용 근거 연결 필드는 뺀다 */
	private static Map<String, Object> without(Map<String, Object> section) {
		Map<String, Object> out = new java.util.LinkedHashMap<>(section);
		out.remove("evidenceId");
		out.remove("sourceIds");
		return out;
	}

	/** ROE(연간 행, 직전 사업연도와 평균한 자본), 영업이익률, 부채비율. 지배주주 값이 없으면 전체 값 */
	static List<Map<String, Object>> ratios(List<Map<String, Object>> rows) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map<String, Object> r : rows) {
			BigDecimal roe = null;
			if ("FY".equals(r.get("periodType"))) {
				String prev = "FY" + (Integer.parseInt(((String) r.get("period")).substring(2)) - 1);
				Map<String, Object> before = rows.stream().filter(x -> prev.equals(x.get("period"))).findFirst().orElse(null);
				Long now = equity(r), then = before == null ? null : equity(before);
				roe = now == null || then == null ? null : div(netIncome(r), (now + then) / 2.0);
			}
			out.add(obj("period", r.get("period"), "periodType", r.get("periodType"), "roe", roe,
					"operatingMargin", div((Long) r.get("operatingIncome"), (Long) r.get("revenue")),
					"debtRatio", div((Long) r.get("totalLiabilities"), (Long) r.get("totalEquity"))));
		}
		return out;
	}

	private static Long netIncome(Map<String, Object> r) {
		return r.get("netIncomeControlling") != null ? (Long) r.get("netIncomeControlling") : (Long) r.get("netIncome");
	}

	private static Long equity(Map<String, Object> r) {
		return r.get("equityControlling") != null ? (Long) r.get("equityControlling") : (Long) r.get("totalEquity");
	}

	/** 분모가 0 이하이면 계산하지 않는다 */
	private static BigDecimal div(Long a, Number b) {
		return a == null || b == null || b.doubleValue() <= 0 ? null : ratio(a / b.doubleValue());
	}

	/** 목록 정렬용: 가장 최근 사업연도 행(rows는 최신순). 없으면 null */
	static Map<String, Object> latestAnnual(List<Map<String, Object>> ratios) {
		return ratios.stream().filter(r -> "FY".equals(r.get("periodType"))).findFirst().orElse(null);
	}
}
