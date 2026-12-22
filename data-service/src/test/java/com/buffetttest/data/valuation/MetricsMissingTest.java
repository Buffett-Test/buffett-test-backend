package com.buffetttest.data.valuation;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import com.buffetttest.data.valuation.Metrics.Fin;
import com.buffetttest.data.valuation.Metrics.Flow;
import com.buffetttest.data.valuation.Metrics.Owned;
import com.buffetttest.data.valuation.Metrics.Quarter;

/** 값이 없는 해와 실제 0을 구분하고, 쓴 연수와 뺀 해·사유 코드를 남긴다(결정 기록 54절) */
class MetricsMissingTest {

	private static final String MISSING = "VALUE_MISSING", MEANINGLESS = "NOT_MEANINGFUL", FEW = "INSUFFICIENT_YEARS";

	/** 투하자본 = 자본 1000 + 차입금 100 − 현금 */
	private static Fin fin(int year, Long op, Long cfo, Long cash, Long interest) {
		return new Fin("FY" + year, false, 1000L, op, new Owned(100L, 100L), new Owned(1000L, 1000L), 500L, 100L, cash, cfo, 0L, 0L, 100L, interest);
	}

	private static Fin cfo(int year, Long cfo) {
		return fin(year, 100L, cfo, 100L, 10L);
	}

	private static Map<String, Object> build(Fin... years) {
		return Metrics.build(1200L, years[0], "FY2025", List.of(years), List.of());
	}

	private static Map<String, Object> screening(Map<String, Object> out, String name) {
		return MetricsTest.metric(out, "screeningMetrics", name);
	}

	/** excluded: "FY2024 VALUE_MISSING" 모양 */
	private static void check(Map<String, Object> out, String name, Object value, String reasonCode, Integer yearsUsed, String... excluded) {
		Map<String, Object> m = screening(out, name);
		assertAll(name, () -> assertEquals(value, m.get("value"), "값"), () -> assertEquals(reasonCode, m.get("reasonCode"), "사유 코드"),
				() -> assertEquals(yearsUsed, m.get("yearsUsed"), "쓴 연수"),
				() -> assertEquals(List.of(excluded), ((List<?>) m.get("excludedYears")).stream()
						.map(e -> ((Map<?, ?>) e).get("period") + " " + ((Map<?, ?>) e).get("reasonCode")).toList(), "뺀 해"));
	}

	// ── 영업현금흐름 ──

	@Test
	void 두_해_모두_값이_없으면_적자가_0번이라고_하지_않는다() {
		Map<String, Object> out = build(cfo(2025, null), cfo(2024, null), cfo(2023, null));
		check(out, "CFO_NEGATIVE_LAST2", null, FEW, 0, "FY2025 VALUE_MISSING", "FY2024 VALUE_MISSING");
		check(out, "FCF_POSITIVE_YEARS_5Y", null, MISSING, 0, "FY2025 VALUE_MISSING", "FY2024 VALUE_MISSING", "FY2023 VALUE_MISSING");
		check(out, "CFO_TO_NET_INCOME_5Y", null, MISSING, 0, "FY2025 VALUE_MISSING", "FY2024 VALUE_MISSING", "FY2023 VALUE_MISSING");
	}

	@Test
	void 두_해_중_한_해만_없어도_적자_연수를_내지_않는다() {
		Map<String, Object> out = build(cfo(2025, -5L), cfo(2024, null), cfo(2023, 7L));
		check(out, "CFO_NEGATIVE_LAST2", null, FEW, 1, "FY2024 VALUE_MISSING");
		check(out, "FCF_POSITIVE_YEARS_5Y", 1L, null, 2, "FY2024 VALUE_MISSING");
		check(out, "CFO_TO_NET_INCOME_5Y", new BigDecimal("0.01"), null, 2, "FY2024 VALUE_MISSING"); // (−5+7) ÷ 200
	}

	@Test
	void 직전_해의_재무가_아예_없으면_더_오래된_해로_대신하지_않는다() {
		check(build(cfo(2025, 5L), cfo(2023, -7L)), "CFO_NEGATIVE_LAST2", null, FEW, 1, "FY2024 VALUE_MISSING");
	}

	@Test
	void 실제_0과_적자는_값으로_센다() {
		check(build(cfo(2025, 0L), cfo(2024, 0L), cfo(2023, 7L)), "CFO_NEGATIVE_LAST2", 0L, null, 2);
		Map<String, Object> out = build(cfo(2025, -1L), cfo(2024, -1L), cfo(2023, -1L));
		check(out, "CFO_NEGATIVE_LAST2", 2L, null, 2);
		check(out, "FCF_POSITIVE_YEARS_5Y", 0L, null, 3);
	}

	// ── 여러 해 지표 ──

	@Test
	void 일부_해의_값이_없으면_있는_해로_계산하고_쓴_연수를_남긴다() {
		Map<String, Object> out = build(fin(2025, 100L, 1L, 100L, 1L), fin(2024, null, 1L, 100L, 1L), fin(2023, -50L, 1L, 100L, 1L), fin(2022, 150L, 1L, 100L, 1L));
		check(out, "OPERATING_PROFIT_YEARS_5Y", 2L, null, 3, "FY2024 VALUE_MISSING");
		check(out, "OPERATING_MARGIN_5Y_AVG", new BigDecimal("0.066667"), null, 3, "FY2024 VALUE_MISSING"); // (0.1−0.05+0.15)/3
		check(out, "OPERATING_MARGIN_PERCENTILE_5Y", new BigDecimal("0.666667"), null, 3, "FY2024 VALUE_MISSING");
		assertTrue(((String) screening(out, "OPERATING_MARGIN_5Y_AVG").get("formula")).contains("3개 연도"));
		assertEquals("FY2022~FY2025", screening(out, "OPERATING_MARGIN_5Y_AVG").get("period"));
		check(out, "NET_INCOME_POSITIVE_YEARS_5Y", 4L, null, 4);
	}

	@Test
	void ROIC_평균은_투하자본이_0_이하인_해와_값이_없는_해를_나눠_적는다() {
		Map<String, Object> out = build(fin(2025, 110L, 1L, 0L, 1L), fin(2024, 110L, 1L, 1100L, 1L), fin(2023, 110L, 1L, null, 1L));
		check(out, "ROIC_5Y_AVG", new BigDecimal("0.1"), null, 1, "FY2024 NOT_MEANINGFUL", "FY2023 VALUE_MISSING"); // 110 ÷ 1100
		assertEquals("FY2025~FY2025", screening(out, "ROIC_5Y_AVG").get("period"));
	}

	@Test
	void 값이_한_해뿐이면_최고와_최저의_차이를_내지_않는다() {
		check(build(fin(2025, 100L, 1L, 0L, 1L), fin(2024, null, 1L, 0L, 1L), fin(2023, null, 1L, 0L, 1L)), "OPERATING_MARGIN_RANGE_5Y", null, FEW, 1,
				"FY2024 VALUE_MISSING", "FY2023 VALUE_MISSING");
	}

	@Test
	void 한_해도_값이_없으면_0이_아니라_null이다() {
		Map<String, Object> out = build(fin(2025, null, 1L, 0L, 1L), fin(2024, null, 1L, 0L, 1L), fin(2023, null, 1L, 0L, 1L));
		check(out, "OPERATING_PROFIT_YEARS_5Y", null, MISSING, 0, "FY2025 VALUE_MISSING", "FY2024 VALUE_MISSING", "FY2023 VALUE_MISSING");
		assertEquals("FY2023~FY2025", screening(out, "OPERATING_PROFIT_YEARS_5Y").get("period"));
	}

	// ── 이자보상배율 ──

	@Test
	void 이자_지급이_0인_것과_값이_없는_것을_구분한다() {
		Map<String, Object> zero = screening(build(fin(2025, 100L, 1L, 0L, 0L)), "INTEREST_COVERAGE");
		assertNull(zero.get("value"));
		assertEquals("NO_INTEREST_PAID", zero.get("reasonCode"));
		assertEquals("이자 지급 없음", zero.get("reason"));
		Map<String, Object> unknown = screening(build(fin(2025, 100L, 1L, 0L, null)), "INTEREST_COVERAGE");
		assertNull(unknown.get("value"));
		assertEquals(MISSING, unknown.get("reasonCode"));
		assertEquals(new BigDecimal("20"), screening(build(fin(2025, 100L, 1L, 0L, 5L)), "INTEREST_COVERAGE").get("value"));
		assertEquals(new BigDecimal("-20"), screening(build(fin(2025, -100L, 1L, 0L, 5L)), "INTEREST_COVERAGE").get("value"));
	}

	// ── 한 기간 지표 ──

	private static void codes(Fin now, Fin before, Map<String, String> annual, Map<String, String> trailing) {
		Map<String, Object> out = build(now, before);
		annual.forEach((name, code) -> assertEquals(code, MetricsTest.metric(out, "annualMetrics", name).get("reasonCode"), "annual " + name));
		trailing.forEach((name, code) -> assertEquals(code, screening(out, name).get("reasonCode"), "trailing " + name));
	}

	@Test
	void 값이_없는_것과_적자_자본잠식을_구분한다() {
		Owned none = new Owned(null, null), loss = new Owned(-1L, -1L);
		codes(new Fin("FY2025", false, null, null, none, none, null, null, null, null, null, null, null, null), cfo(2024, 1L),
				Map.of("PER", MISSING, "PBR", MISSING, "ROE", MISSING, "ROIC", MISSING, "FCF_YIELD", MISSING),
				Map.of("PER", MISSING, "PBR", MISSING, "ROE", MISSING, "OPERATING_INCOME", MISSING, "NET_INCOME_TO_OPERATING_INCOME", MISSING,
						"TOTAL_EQUITY", MISSING, "DEBT_RATIO", MISSING, "DEBT_RATIO_CHANGE", MISSING, "INTEREST_COVERAGE", MISSING));
		Owned deficit = new Owned(-5000L, -5000L);
		codes(new Fin("FY2025", false, 1000L, -10L, loss, deficit, 500L, 100L, 100L, 1L, 1L, 0L, 1L, 1L), cfo(2024, 1L),
				Map.of("PER", MEANINGLESS, "PBR", MEANINGLESS, "ROE", MEANINGLESS, "ROIC", MEANINGLESS),
				Map.of("PER", MEANINGLESS, "PBR", MEANINGLESS, "ROE", MEANINGLESS, "NET_INCOME_TO_OPERATING_INCOME", MEANINGLESS,
						"DEBT_RATIO", MEANINGLESS, "DEBT_RATIO_CHANGE", MEANINGLESS));
	}

	@Test
	void 다섯_해_순이익_합이_적자면_결측이_아니라_뜻이_없는_값이다() {
		Fin loss = new Fin("FY2025", false, 1000L, 100L, new Owned(-900L, -900L), new Owned(1000L, 1000L), 500L, 100L, 100L, 1L, 0L, 0L, 100L, 1L);
		Map<String, Object> out = build(loss, cfo(2024, 1L), cfo(2023, 1L));
		check(out, "PER_NORMALIZED_5Y", null, MEANINGLESS, 3);
		check(out, "CFO_TO_NET_INCOME_5Y", null, MEANINGLESS, 3);
	}

	@Test
	void 분기_매출이_0이면_뜻이_없고_분기_값이_없으면_결측이다() {
		Fin fy = cfo(2025, 1L);
		Quarter noSales = new Quarter("2025Q4", new Flow(0L, 1L), new Flow(0L, 1L)), empty = new Quarter("2025Q4", Flow.NONE, Flow.NONE);
		Map<String, Object> zero = Metrics.build(1200L, fy, "FY2025", List.of(fy), List.of(noSales));
		Map<String, Object> none = Metrics.build(1200L, fy, "FY2025", List.of(fy), List.of(empty));
		for (String name : List.of("OPERATING_MARGIN_CHANGE_YOY", "REVENUE_GROWTH_YOY")) {
			assertEquals(MEANINGLESS, screening(zero, name).get("reasonCode"), name);
			assertEquals(MISSING, screening(none, name).get("reasonCode"), name);
		}
		assertEquals(MISSING, screening(none, "IMPROVED_QUARTERS_4Q").get("reasonCode"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void 값이_없는_지표에만_사유와_코드가_있고_여러_해_지표에는_모두_연수가_있다() {
		for (Map<String, Object> out : List.of(build(cfo(2025, 1L), cfo(2024, 1L), cfo(2023, 1L)), build(cfo(2025, null)),
				build(fin(2025, null, null, null, null), fin(2024, 1L, 1L, 1L, 1L), fin(2023, null, null, null, null)))) {
			for (String list : List.of("annualMetrics", "screeningMetrics")) {
				for (Map<String, Object> m : (List<Map<String, Object>>) out.get(list)) {
					String name = (String) m.get("name");
					if (m.get("value") == null) {
						assertNotNull(m.get("reason"), name);
						assertNotNull(m.get("reasonCode"), name);
					} else {
						assertFalse(m.containsKey("reason") || m.containsKey("reasonCode"), name);
					}
					boolean years = name.contains("_5Y") || name.equals("CFO_NEGATIVE_LAST2");
					assertEquals(years, m.containsKey("yearsUsed") && m.containsKey("excludedYears"), name);
				}
			}
		}
	}
}
