package com.buffetttest.data.dart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.buffetttest.data.dart.Metrics.Fin;
import com.buffetttest.data.dart.Metrics.Quarter;

class MetricsTest {

	// period, revenue, op, ni, eqOwn, equity, liabilities, borrowings, cash, cfo, capex, tax, pretax, da, interestPaid
	static final Fin FY25 = new Fin("FY2025", true, 1000L, 100L, 80L, 800L, 900L, 450L, 300L, 100L, 120L, 50L, 25L, 100L, 40L, 10L);
	static final Fin FY24 = new Fin("FY2024", true, 900L, 90L, 60L, 700L, 800L, 400L, 300L, 100L, -10L, 40L, 30L, 100L, null, 10L);
	static final Fin FY23 = new Fin("FY2023", true, 800L, -10L, -20L, 650L, 750L, 400L, 300L, 50L, -5L, 30L, 5L, -15L, null, 10L);
	static final List<Fin> ANNUAL = List.of(FY25, FY24, FY23);

	@SuppressWarnings("unchecked")
	static Map<String, Object> metric(Map<String, Object> out, String list, String name) {
		return ((List<Map<String, Object>>) out.get(list)).stream().filter(m -> m.get("name").equals(name)).findFirst().orElseThrow();
	}

	static BigDecimal d(String s) {
		return new BigDecimal(s);
	}

	static Map<String, Object> build(Fin ttm, List<Fin> annual, List<Quarter> quarters) {
		return Metrics.build(1200L, ttm, "2026Q3", annual, quarters, "연결");
	}

	@Test
	void 확정_사업연도_지표는_시가총액과_최근_사업연도_재무를_결합한다() {
		Map<String, Object> out = build(FY25, ANNUAL, List.of());
		assertEquals(d("15"), metric(out, "annualMetrics", "PER").get("value"));
		assertEquals(d("1.5"), metric(out, "annualMetrics", "PBR").get("value"));
		assertEquals(d("0.106667"), metric(out, "annualMetrics", "ROE").get("value")); // 80 ÷ (800+700)/2
		assertEquals(d("0.068182"), metric(out, "annualMetrics", "ROIC").get("value")); // 100×(1−25%) ÷ (900+300−100)
		assertEquals(d("0.058333"), metric(out, "annualMetrics", "FCF_YIELD").get("value")); // (120−50) ÷ 1200
		assertEquals(d("1.428571"), metric(out, "annualMetrics", "NET_DEBT_TO_EBITDA").get("value")); // 200 ÷ 140
		assertEquals(d("10"), metric(out, "annualMetrics", "EV_TO_EBITDA").get("value")); // (1200+200) ÷ 140
		Map<String, Object> per = metric(out, "annualMetrics", "PER");
		assertEquals("FY2025", per.get("period"));
		assertEquals("FY", per.get("periodType"));
		assertEquals("MULTIPLE", per.get("unit"));
		assertEquals("연결 지배주주", per.get("scope"));
	}

	@Test
	void 감가상각비가_없으면_EBITDA_지표는_null과_사유() {
		Map<String, Object> out = build(FY24, List.of(FY24, FY23), List.of());
		Map<String, Object> m = metric(out, "annualMetrics", "NET_DEBT_TO_EBITDA");
		assertNull(m.get("value"));
		assertTrue(((String) m.get("reason")).contains("감가상각비"));
		assertNull(metric(out, "annualMetrics", "EV_TO_EBITDA").get("value"));
	}

	@Test
	void 감가상각비는_있고_영업이익이_없으면_EBITDA_지표는_null과_사유() {
		// 금융업처럼 구조화 손익에 영업이익 행이 없는 회사. 예전에는 NPE로 사전 선별 전체가 500이었다
		Fin noOp = new Fin("FY2025", true, 1000L, null, 80L, 800L, 900L, 450L, 300L, 100L, 120L, 50L, 25L, 100L, 40L, 10L);
		Map<String, Object> out = build(noOp, List.of(noOp, FY24), List.of());
		for (String name : new String[] {"NET_DEBT_TO_EBITDA", "EV_TO_EBITDA"}) {
			Map<String, Object> m = metric(out, "annualMetrics", name);
			assertNull(m.get("value"));
			assertTrue(((String) m.get("reason")).contains("영업이익"), name);
		}
	}

	@Test
	void ROIC_세율은_0에서_50퍼센트로_자르고_세전_적자면_법정세율() {
		assertEquals(0.5, Metrics.taxRate(80L, 100L));
		assertEquals(0.0, Metrics.taxRate(-5L, 100L));
		assertEquals(0.242, Metrics.taxRate(5L, -15L));
		assertEquals(0.242, Metrics.taxRate(null, 100L));
	}

	@Test
	void 최근_4분기_PER은_적자면_null이고_PBR은_최근_분기말_자본() {
		Fin ttm = new Fin("2025Q4~2026Q3", true, 1100L, -5L, -5L, 600L, 700L, 500L, 300L, 100L, 10L, 5L, 0L, -5L, null, 10L);
		Map<String, Object> out = build(ttm, ANNUAL, List.of());
		Map<String, Object> per = metric(out, "screeningMetrics", "PER");
		assertNull(per.get("value"));
		assertTrue(((String) per.get("reason")).contains("적자"));
		assertEquals("TTM", per.get("periodType"));
		Map<String, Object> pbr = metric(out, "screeningMetrics", "PBR");
		assertEquals(d("2"), pbr.get("value"));
		assertEquals("2026Q3", pbr.get("period"));
	}

	@Test
	void 다섯_개_연도_지표는_있는_연도만으로_계산하고_연도_수를_적는다() {
		Map<String, Object> out = build(FY25, ANNUAL, List.of());
		Map<String, Object> margin = metric(out, "screeningMetrics", "OPERATING_MARGIN_5Y_AVG");
		assertEquals(d("0.0625"), margin.get("value")); // (0.1 + 0.1 − 0.0125) ÷ 3
		assertTrue(((String) margin.get("formula")).contains("3개 연도"));
		assertEquals(2L, metric(out, "screeningMetrics", "OPERATING_PROFIT_YEARS_5Y").get("value"));
		assertEquals(1L, metric(out, "screeningMetrics", "CFO_NEGATIVE_LAST2").get("value"));
		assertEquals(d("30"), metric(out, "screeningMetrics", "PER_NORMALIZED_5Y").get("value")); // 1200 ÷ ((80+60−20)/3)
		assertEquals(3L, metric(out, "screeningMetrics", "ANNUAL_YEARS").get("value"));
	}

	@Test
	void 실적_개선은_최근_분기_단독을_전년_동기와_비교한다() {
		List<Quarter> q = List.of(
				new Quarter("2026Q3", new Metrics.Flow(300L, 45L, 30L), new Metrics.Flow(250L, 25L, 20L)),
				new Quarter("2026Q2", new Metrics.Flow(280L, 30L, 20L), new Metrics.Flow(260L, 35L, 25L)),
				new Quarter("2026Q1", new Metrics.Flow(260L, 20L, 15L), new Metrics.Flow(240L, 10L, 5L)),
				new Quarter("2025Q4", new Metrics.Flow(270L, -5L, -3L), new Metrics.Flow(250L, 5L, 2L)));
		Map<String, Object> out = build(FY25, ANNUAL, q);
		assertEquals(d("0.05"), metric(out, "screeningMetrics", "OPERATING_MARGIN_CHANGE_YOY").get("value")); // 0.15 − 0.10
		assertEquals(d("0.2"), metric(out, "screeningMetrics", "REVENUE_GROWTH_YOY").get("value"));
		assertEquals(2L, metric(out, "screeningMetrics", "IMPROVED_QUARTERS_4Q").get("value"));
		assertEquals(2L, metric(out, "screeningMetrics", "DECLINED_QUARTERS_4Q").get("value"));
		assertEquals(3L, metric(out, "screeningMetrics", "PROFITABLE_QUARTERS_4Q").get("value"));
		assertEquals("2026Q3", metric(out, "screeningMetrics", "OPERATING_MARGIN_CHANGE_YOY").get("period"));
	}

	@Test
	void 분기_자료가_없으면_실적_개선_지표는_null() {
		Map<String, Object> out = build(FY25, ANNUAL, List.of());
		assertNull(metric(out, "screeningMetrics", "IMPROVED_QUARTERS_4Q").get("value"));
	}

	// ── 재무제표 행 → 입력 ──

	static Map<String, String> r(String sj, String id, String nm, String th, String fr) {
		return Map.of("sj_div", sj, "account_id", id, "account_nm", nm, "thstrm_amount", th, "frmtrm_amount", fr);
	}

	@Test
	void 감가상각비는_합계_행이_있으면_그것만_쓰고_없으면_항목을_더한다() {
		List<Map<String, String>> split = List.of(
				r("CF", "dart_AdjustmentsForDepreciationExpense", "감가상각비", "100", "90"),
				r("CF", "ifrs-full_AdjustmentsForAmortisationExpense", "무형자산상각비", "20", "10"),
				r("CF", "-표준계정코드 미사용-", "사용권자산상각비", "5", "5"),
				r("CF", "dart_AdjustmentForDecreaseIncreaseInLoansAtAmortisedCost", "상각후원가 측정 대출채권", "999", "999"));
		assertEquals(125L, Metrics.depreciation(split, "thstrm_amount"));
		List<Map<String, String>> total = List.of(
				r("CF", "ifrs-full_AdjustmentsForDepreciationAndAmortisationExpense", "감가상각비 및 상각비", "300", "1"),
				r("CF", "ifrs-full_AdjustmentsForDepreciationExpense", "감가상각비", "200", "1"));
		assertEquals(300L, Metrics.depreciation(total, "thstrm_amount"));
		assertNull(Metrics.depreciation(List.of(r("CF", "x", "조정", "1", "1")), "thstrm_amount"));
	}

	@Test
	void 재무제표_행에서_지배주주_값과_세금_이자를_읽는다() {
		List<Map<String, String>> st = List.of(
				r("IS", "ifrs-full_Revenue", "매출액", "1000", "900"),
				r("IS", "dart_OperatingIncomeLoss", "영업이익", "100", "90"),
				r("IS", "ifrs-full_ProfitLoss", "당기순이익", "85", "60"),
				r("IS", "ifrs-full_ProfitLossAttributableToOwnersOfParent", "지배기업 소유주지분", "80", "55"),
				r("IS", "ifrs-full_IncomeTaxExpenseContinuingOperations", "법인세비용", "25", "30"),
				r("IS", "ifrs-full_ProfitLossBeforeTax", "법인세비용차감전순이익", "110", "90"),
				r("BS", "ifrs-full_Equity", "자본총계", "900", "800"),
				r("CF", "ifrs-full_InterestPaidClassifiedAsOperatingActivities", "이자의 지급", "-10", "-8"),
				r("CF", "ifrs-full_PurchaseOfPropertyPlantAndEquipmentClassifiedAsInvestingActivities", "유형자산의 취득", "-40", "-30"),
				r("CF", "ifrs-full_PurchaseOfIntangibleAssetsClassifiedAsInvestingActivities", "무형자산의 취득", "-7", ""));
		Fin f = Metrics.fin("FY2025", st, "thstrm_amount", "thstrm_amount", "thstrm_amount");
		assertTrue(f.controlling());
		assertEquals(80L, f.ni());
		assertEquals(900L, f.eqOwn()); // 지배주주 자본이 없으면 자본총계
		assertEquals(25L, f.tax());
		assertEquals(110L, f.pretax());
		assertEquals(10L, f.interestPaid());
		assertEquals(47L, f.capex()); // 유형 40 + 무형 7
		Fin prior = Metrics.fin("FY2024", st, "frmtrm_amount", "frmtrm_amount", "frmtrm_amount");
		assertEquals(55L, prior.ni());
		assertNull(prior.da());
		assertEquals(30L, prior.capex());
	}

	@Test
	void 최근_4분기는_사업연도_더하기_올해_누계_빼기_전년_동기_누계() {
		Fin fy = new Fin("FY2025", true, 1000L, 100L, 80L, 800L, 900L, 1L, 1L, 1L, 120L, 50L, 25L, 100L, 40L, 10L);
		Fin cum = new Fin("2026Q3", true, 800L, 90L, 70L, 850L, 950L, 2L, 2L, 2L, 100L, 30L, 20L, 90L, null, 8L);
		Fin prior = new Fin("2025Q3", true, 700L, 70L, 60L, null, null, null, null, null, 90L, 35L, 15L, 75L, 30L, 7L);
		Fin t = Metrics.ttm(fy, cum, prior);
		assertEquals("2025Q4~2026Q3", t.period());
		assertEquals(1100L, t.revenue());
		assertEquals(90L, t.ni());
		assertEquals(850L, t.eqOwn()); // 재무상태는 최근 분기말
		assertNull(t.da()); // 하나라도 없으면 null
		assertEquals(fy, Metrics.ttm(fy, null, null)); // 최신이 사업보고서
	}

	@Test
	void 분기_단독은_석_달_값과_전년_동기이고_4분기는_사업연도에서_3분기_누계를_뺀다() {
		List<Map<String, String>> q3 = List.of(Map.of("sj_div", "IS", "account_id", "dart_OperatingIncomeLoss", "account_nm", "영업이익",
				"thstrm_amount", "30", "thstrm_add_amount", "80", "frmtrm_q_amount", "20", "frmtrm_add_amount", "60"));
		Quarter q = Metrics.quarter(new Reports.Period(2025, 9), q3, null);
		assertEquals("2025Q3", q.period());
		assertEquals(30L, q.now().op());
		assertEquals(20L, q.prior().op());
		List<Map<String, String>> fy = List.of(r("IS", "dart_OperatingIncomeLoss", "영업이익", "110", "75"));
		Quarter q4 = Metrics.quarter(new Reports.Period(2025, 12), fy, q3);
		assertEquals("2025Q4", q4.period());
		assertEquals(30L, q4.now().op()); // 110 − 80
		assertEquals(15L, q4.prior().op()); // 75 − 60
		List<Map<String, String>> q1 = List.of(Map.of("sj_div", "IS", "account_id", "dart_OperatingIncomeLoss", "account_nm", "영업이익",
				"thstrm_amount", "40", "frmtrm_add_amount", "35"));
		assertEquals(35L, Metrics.quarter(new Reports.Period(2026, 3), q1, null).prior().op()); // 1분기 전년 동기는 누계 필드만 있는 회사
	}
}
