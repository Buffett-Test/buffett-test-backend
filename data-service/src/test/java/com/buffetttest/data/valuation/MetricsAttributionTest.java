package com.buffetttest.data.valuation;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import com.buffetttest.data.dart.Reports.Period;
import com.buffetttest.data.dart.Statement;
import com.buffetttest.data.valuation.Metrics.Fin;
import com.buffetttest.data.valuation.Metrics.Flow;
import com.buffetttest.data.valuation.Metrics.Quarter;

/** 순이익과 자본의 귀속(지배주주·전체)을 섞지 않는다. 시가총액은 1200이고 재무는 재무제표 행에서 읽는다 */
class MetricsAttributionTest {

	private static final String OWN = "연결 지배주주", TOTAL = "연결 전체(지배주주 값 없음)";

	/** null이면 그 행이 없는 재무제표 */
	private static Fin fin(String period, Long ni, Long niOwn, Long eq, Long eqOwn) {
		return fin(period, false, ni, niOwn, eq, eqOwn);
	}

	private static Fin separate(String period, Long ni, Long eq) {
		return fin(period, true, ni, null, eq, null);
	}

	private static Fin fin(String period, boolean separate, Long ni, Long niOwn, Long eq, Long eqOwn) {
		List<Map<String, String>> rows = new ArrayList<>();
		add(rows, "IS", "ifrs-full_ProfitLoss", ni);
		add(rows, "IS", "ifrs-full_ProfitLossAttributableToOwnersOfParent", niOwn);
		add(rows, "BS", "ifrs-full_Equity", eq);
		add(rows, "IS", "ifrs-full_Revenue", 1000L);
		add(rows, "IS", "dart_OperatingIncomeLoss", 100L);
		add(rows, "BS", "ifrs-full_Liabilities", eq);
		add(rows, "CF", "ifrs-full_CashFlowsFromUsedInOperatingActivities", 150L);
		add(rows, "BS", "ifrs-full_EquityAttributableToOwnersOfParent", eqOwn);
		return Metrics.fin(period, new Statement(rows, separate), "thstrm_amount", "thstrm_amount", "thstrm_amount");
	}

	private static void add(List<Map<String, String>> rows, String sj, String id, Long value) {
		if (value != null) {
			rows.add(Map.of("sj_div", sj, "account_id", id, "account_nm", "", "thstrm_amount", "" + value));
		}
	}

	private static Map<String, Object> build(Fin ttm, List<Fin> annual) {
		return Metrics.build(1200L, ttm, "2026Q3", annual, List.of());
	}

	private static void check(Map<String, Object> out, String list, String name, String value, String scope) {
		Map<String, Object> m = MetricsTest.metric(out, list, name);
		assertAll(list + " " + name, () -> assertEquals(new BigDecimal(value), m.get("value"), "값"),
				() -> assertEquals(scope, m.get("scope"), "범위"),
				() -> assertEquals(scope.startsWith("별도") ? null : scope.equals(OWN) ? "CONTROLLING" : "TOTAL", m.get("attribution"), "귀속"));
	}

	private static void annual(Long niOwn, boolean equityOwn, String[] per, String[] pbr, String[] roe) {
		Fin now = fin("FY2025", 100L, niOwn, 900L, equityOwn ? 800L : null);
		Fin before = fin("FY2024", 90L, niOwn, 800L, equityOwn ? 700L : null);
		Map<String, Object> out = build(now, List.of(now, before));
		assertAll(() -> check(out, "annualMetrics", "PER", per[0], per[1]), () -> check(out, "annualMetrics", "PBR", pbr[0], pbr[1]),
				() -> check(out, "annualMetrics", "ROE", roe[0], roe[1]));
	}

	private static String[] v(String value, String scope) {
		return new String[] {value, scope};
	}

	@Test
	void 순이익과_자본이_모두_지배주주면_지금과_같다() {
		annual(80L, true, v("15", OWN), v("1.5", OWN), v("0.106667", OWN)); // 80 ÷ (800+700)/2
	}

	@Test
	void 순이익만_전체면_PBR은_지배주주이고_ROE는_자본도_전체로_나눈다() {
		annual(null, true, v("12", TOTAL), v("1.5", OWN), v("0.117647", TOTAL)); // 100 ÷ (900+800)/2
	}

	@Test
	void 자본만_전체면_PER은_지배주주이고_ROE는_순이익도_전체를_쓴다() {
		annual(80L, false, v("15", OWN), v("1.333333", TOTAL), v("0.117647", TOTAL));
	}

	@Test
	void 둘_다_없으면_모두_전체다() {
		annual(null, false, v("12", TOTAL), v("1.333333", TOTAL), v("0.117647", TOTAL));
	}

	@Test
	void 기초_자본만_전체여도_ROE는_모두_전체로_계산한다() {
		Fin now = fin("FY2025", 100L, 80L, 900L, 800L);
		Map<String, Object> out = build(now, List.of(now, fin("FY2024", 90L, 70L, 800L, null)));
		check(out, "annualMetrics", "ROE", "0.117647", TOTAL);
	}

	@Test
	void 전년_누계만_전체면_최근_4분기도_세_기간_모두_전체로_계산한다() {
		trailing(fin("FY2025", 100L, 80L, 900L, 800L), fin("2026Q3", 88L, 70L, 950L, 850L), fin("2025Q3", 66L, null, null, null));
	}

	/** 팬오션(028670) 모양: 분기보고서에만 지배주주 순이익이 없다 */
	@Test
	void 사업연도만_지배주주면_최근_4분기도_세_기간_모두_전체로_계산한다() {
		trailing(fin("FY2025", 100L, 80L, 900L, 800L), fin("2026Q3", 88L, null, 950L, 850L), fin("2025Q3", 66L, null, null, null));
	}

	private static void trailing(Fin fy, Fin cum, Fin prior) {
		Map<String, Object> out = build(Metrics.ttm(fy, cum, prior), List.of(fy));
		assertAll(() -> check(out, "screeningMetrics", "PER", "9.836066", TOTAL), // 1200 ÷ (100+88−66)
				() -> check(out, "screeningMetrics", "PBR", "1.411765", OWN), // 1200 ÷ 850
				() -> check(out, "screeningMetrics", "ROE", "0.128421", TOTAL)); // 122 ÷ 950
	}

	@Test
	void 다섯_해_지표는_지배주주_순이익이_없는_해를_뺀다() {
		List<Fin> years = List.of(fin("FY2025", 100L, 80L, 900L, 800L), fin("FY2024", 90L, 60L, 800L, 600L), fin("FY2023", 70L, 40L, 700L, 400L),
				fin("FY2022", 200L, null, 650L, 400L), fin("FY2021", 300L, null, 600L, 400L));
		Map<String, Object> out = build(years.getFirst(), years);
		assertAll(() -> check(out, "screeningMetrics", "PER_NORMALIZED_5Y", "20", OWN), // 1200 ÷ (80+60+40)/3
				() -> check(out, "screeningMetrics", "ROE_5Y_AVG", "0.1", OWN),
				() -> check(out, "screeningMetrics", "ROE_RANGE_5Y", "0", OWN),
				() -> assertEquals(5L, screening(out, "ANNUAL_YEARS").get("value")),
				() -> assertEquals("FY2023~FY2025", screening(out, "PER_NORMALIZED_5Y").get("period")),
				() -> assertEquals(excluded("ATTRIBUTION_MISSING"), screening(out, "PER_NORMALIZED_5Y").get("excludedYears")),
				() -> assertEquals(excluded("ATTRIBUTION_MISSING"), screening(out, "ROE_5Y_AVG").get("excludedYears")),
				() -> assertEquals(3L, screening(out, "NET_INCOME_POSITIVE_YEARS_5Y").get("value")),
				// 귀속이 필요 없는 지표는 다섯 해를 모두 쓴다
				() -> assertEquals(5L, screening(out, "OPERATING_PROFIT_YEARS_5Y").get("value")),
				() -> assertEquals(List.of(), screening(out, "OPERATING_PROFIT_YEARS_5Y").get("excludedYears")));
	}

	@Test
	void 지배주주_순이익이_있는_해가_셋보다_적으면_모든_해를_전체로_계산한다() {
		allTotal(fin("FY2025", 100L, 80L, 900L, 800L), fin("FY2024", 90L, 60L, 800L, 600L), fin("FY2023", 110L, null, 700L, 400L));
	}

	@Test
	void 최근_해에_지배주주_순이익이_없으면_모든_해를_전체로_계산한다() {
		allTotal(fin("FY2025", 100L, null, 900L, 800L), fin("FY2024", 90L, 60L, 800L, 600L), fin("FY2023", 110L, 70L, 700L, 400L),
				fin("FY2022", 100L, 50L, 600L, 300L));
	}

	private static void allTotal(Fin... years) {
		check(build(years[0], List.of(years)), "screeningMetrics", "PER_NORMALIZED_5Y", "12", TOTAL); // 세 해 평균도 네 해 평균도 100
	}

	@Test
	void 자본에만_지배주주_값이_없는_해는_ROE에서만_뺀다() {
		List<Fin> years = List.of(fin("FY2025", 100L, 80L, 900L, 800L), fin("FY2024", 90L, 60L, 800L, 600L), fin("FY2023", 70L, 40L, 700L, 400L),
				fin("FY2022", 60L, 20L, 650L, null));
		Map<String, Object> out = build(years.getFirst(), years);
		assertAll(() -> check(out, "screeningMetrics", "PER_NORMALIZED_5Y", "24", OWN), // 1200 ÷ (80+60+40+20)/4
				() -> check(out, "screeningMetrics", "ROE_5Y_AVG", "0.1", OWN),
				() -> assertEquals(List.of(), screening(out, "PER_NORMALIZED_5Y").get("excludedYears")),
				() -> assertEquals("FY2023~FY2025", screening(out, "ROE_5Y_AVG").get("period")));
	}

	@Test
	void 영업현금흐름은_연결_전체라_전체_순이익으로_나눈다() {
		List<Fin> years = List.of(fin("FY2025", 100L, 80L, 900L, 800L), fin("FY2024", 90L, 60L, 800L, 600L), fin("FY2023", 110L, 40L, 700L, 400L));
		check(build(years.getFirst(), years), "screeningMetrics", "CFO_TO_NET_INCOME_5Y", "1.5", "연결"); // 450 ÷ 300
	}

	// ── 연결·별도 ──

	@Test
	void 최근_사업연도와_연결_별도가_다른_해는_5년_지표에서_뺀다() {
		List<Fin> years = List.of(fin("FY2025", 100L, 80L, 900L, 800L), fin("FY2024", 90L, 60L, 800L, 600L), fin("FY2023", 70L, 40L, 700L, 400L),
				separate("FY2022", 900L, 650L), separate("FY2021", 900L, 600L));
		Map<String, Object> out = build(years.getFirst(), years);
		assertAll(() -> check(out, "screeningMetrics", "PER_NORMALIZED_5Y", "20", OWN),
				() -> assertEquals(3L, screening(out, "OPERATING_PROFIT_YEARS_5Y").get("value")),
				() -> assertEquals("FY2023~FY2025", screening(out, "OPERATING_MARGIN_5Y_AVG").get("period")),
				() -> assertEquals(excluded("BASIS_MIXED"), screening(out, "OPERATING_MARGIN_5Y_AVG").get("excludedYears")),
				() -> assertEquals(excluded("BASIS_MIXED"), screening(out, "PER_NORMALIZED_5Y").get("excludedYears")),
				() -> assertEquals(5L, screening(out, "ANNUAL_YEARS").get("value")));
	}

	@Test
	void 연결_별도가_같은_해가_셋보다_적으면_5년_지표를_내지_않는다() {
		List<Fin> years = List.of(fin("FY2025", 100L, 80L, 900L, 800L), fin("FY2024", 90L, 60L, 800L, 600L), separate("FY2023", 70L, 700L));
		Map<String, Object> out = build(years.getFirst(), years);
		for (String name : List.of("PER_NORMALIZED_5Y", "ROIC_5Y_AVG", "OPERATING_MARGIN_5Y_AVG", "OPERATING_MARGIN_RANGE_5Y",
				"OPERATING_MARGIN_PERCENTILE_5Y", "ROE_5Y_AVG", "ROE_RANGE_5Y", "OPERATING_PROFIT_YEARS_5Y", "NET_INCOME_POSITIVE_YEARS_5Y",
				"FCF_POSITIVE_YEARS_5Y", "CFO_TO_NET_INCOME_5Y")) {
			missing(out, name, "INSUFFICIENT_YEARS");
		}
		assertEquals(3L, screening(out, "ANNUAL_YEARS").get("value"));
		assertEquals(0L, screening(out, "CFO_NEGATIVE_LAST2").get("value"));
	}

	@Test
	void 최근_두_해의_연결_별도가_다르면_영업현금흐름_적자_연수를_내지_않는다() {
		List<Fin> years = List.of(fin("FY2025", 100L, 80L, 900L, 800L), separate("FY2024", 90L, 800L));
		missing(build(years.getFirst(), years), "CFO_NEGATIVE_LAST2", "BASIS_MIXED");
	}

	@Test
	void 최근_4분기의_연결_별도가_섞이면_합산_지표와_부채비율_변화를_내지_않는다() {
		List<Fin> years = List.of(separate("FY2025", 100L, 900L), separate("FY2024", 90L, 800L), separate("FY2023", 110L, 700L));
		Map<String, Object> out = build(Metrics.ttm(years.getFirst(), fin("2026Q3", 88L, 70L, 950L, 850L), fin("2025Q3", 66L, 50L, null, null)), years);
		for (String name : List.of("PER", "ROE", "OPERATING_INCOME", "NET_INCOME_TO_OPERATING_INCOME", "OPERATING_MARGIN_PERCENTILE_5Y",
				"DEBT_RATIO_CHANGE")) {
			missing(out, name, "BASIS_MIXED");
		}
		assertAll(() -> check(out, "screeningMetrics", "PBR", "1.411765", OWN), // 분기 말 자본만 쓴다
				() -> assertEquals(950L, screening(out, "TOTAL_EQUITY").get("value")),
				() -> check(out, "screeningMetrics", "DEBT_RATIO", "1", "연결"),
				// 확정 사업연도와 5년 지표는 별도 재무끼리 계산한 값이다
				() -> check(out, "annualMetrics", "PER", "12", "별도 전체(지배주주 값 없음)"),
				() -> check(out, "screeningMetrics", "PER_NORMALIZED_5Y", "12", "별도 전체(지배주주 값 없음)"),
				() -> check(out, "screeningMetrics", "OPERATING_MARGIN_5Y_AVG", "0.1", "별도"));
	}

	@Test
	void 별도_재무의_지배주주_표시는_귀속으로_쓰지_않는다() {
		assertEquals(new Metrics.Owned(100L, null), fin("FY2025", true, 100L, 80L, 900L, 800L).ni());
	}

	@Test
	void 사업보고서와_3분기보고서의_연결_별도가_다르면_4분기_단독과_분기_수_지표를_내지_않는다() {
		Statement annual = income("100", "90", false), third = income("30", "20", true);
		Quarter q4 = Metrics.quarter(new Period(2025, 12), annual, third);
		Quarter plain = new Quarter("2026Q1", new Flow(100L, 10L), new Flow(90L, 5L));
		List<Fin> years = List.of(fin("FY2025", 100L, 80L, 900L, 800L));
		Map<String, Object> within = Metrics.build(1200L, years.getFirst(), "2026Q3", years, List.of(plain, plain, plain, q4));
		for (String name : List.of("IMPROVED_QUARTERS_4Q", "DECLINED_QUARTERS_4Q", "PROFITABLE_QUARTERS_4Q")) {
			missing(within, name, "BASIS_MIXED");
		}
		assertEquals(new BigDecimal("0.111111"), screening(within, "REVENUE_GROWTH_YOY").get("value"));
		// 최근 분기가 그 4분기이면 전년 대비 지표도 내지 않는다
		Map<String, Object> latest = Metrics.build(1200L, years.getFirst(), "FY2025", years, List.of(q4, plain, plain, plain));
		missing(latest, "OPERATING_MARGIN_CHANGE_YOY", "BASIS_MIXED");
		missing(latest, "REVENUE_GROWTH_YOY", "BASIS_MIXED");
		// 두 보고서의 기준이 같으면 그대로 낸다
		Quarter same = Metrics.quarter(new Period(2025, 12), annual, income("30", "20", false));
		assertEquals(4L, screening(Metrics.build(1200L, years.getFirst(), "2026Q3", years, List.of(plain, plain, plain, same)),
				"PROFITABLE_QUARTERS_4Q").get("value"));
	}

	private static Statement income(String now, String prior, boolean separate) {
		return new Statement(List.of(Map.of("sj_div", "IS", "account_id", "dart_OperatingIncomeLoss", "account_nm", "", "thstrm_amount", now,
				"thstrm_add_amount", now, "frmtrm_amount", prior, "frmtrm_add_amount", prior),
				Map.of("sj_div", "IS", "account_id", "ifrs-full_Revenue", "account_nm", "", "thstrm_amount", now + "0",
						"thstrm_add_amount", now + "0", "frmtrm_amount", prior + "0", "frmtrm_add_amount", prior + "0")), separate);
	}

	private static Map<String, Object> screening(Map<String, Object> out, String name) {
		return MetricsTest.metric(out, "screeningMetrics", name);
	}

	private static void missing(Map<String, Object> out, String name, String reasonCode) {
		Map<String, Object> m = screening(out, name);
		assertAll(name, () -> assertNull(m.get("value")), () -> assertNotNull(m.get("reason")), () -> assertEquals(reasonCode, m.get("reasonCode")));
	}

	/** FY2022·FY2021이 같은 사유로 빠졌을 때 */
	private static List<Map<String, Object>> excluded(String reasonCode) {
		return List.of(Map.of("period", "FY2022", "reasonCode", reasonCode), Map.of("period", "FY2021", "reasonCode", reasonCode));
	}
}
