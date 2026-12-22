package com.buffetttest.data.valuation;

import static com.buffetttest.data.JsonDoc.obj;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;
import com.buffetttest.data.dart.Reports.Period;
import com.buffetttest.data.dart.Statement;
import com.buffetttest.data.krx.PriceHistory;
import com.buffetttest.data.valuation.Metrics.Fin;
import com.buffetttest.data.valuation.Metrics.Owned;

/** 최대 5개 사업연도의 연도별 실적 (A09-06) */
class AnnualHistoryTest {

	private static Fin fin(int year, boolean separate, Long op, Owned ni, Owned equity, Long cfo, Long capex) {
		return new Fin("FY" + year, separate, 1000L, op, ni, equity, 500L, 100L, 100L, cfo, capex, 0L, 100L, 10L);
	}

	private static Fin fin(int year, long op, long ni) {
		return fin(year, false, op, new Owned(ni + 5, ni), new Owned(1100L, 1000L), ni * 2, 30L);
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> history(Map<String, Object> built) {
		return (List<Map<String, Object>>) built.get("annualHistory");
	}

	private static Map<String, Object> build(Fin... years) {
		return Metrics.build(1200L, years[0], "FY2025", List.of(years), List.of());
	}

	@Test
	void 연도별_행은_재무_행과_같은_이름으로_최근_연도부터_담는다() {
		List<Map<String, Object>> rows = history(build(fin(2025, 90, 50), fin(2024, 80, 40)));
		assertEquals(obj("period", "FY2025", "periodType", "FY", "consolidation", "CONSOLIDATED", "revenue", 1000L, "operatingIncome", 90L, "netIncome", 55L,
				"netIncomeControlling", 50L, "totalEquity", 1100L, "equityControlling", 1000L, "cfo", 100L, "capex", 30L, "missing", List.of()),
				rows.getFirst());
		assertEquals(List.of("FY2025", "FY2024"), rows.stream().map(r -> r.get("period")).toList()); // 없는 연도는 만들지 않는다
	}

	@Test
	void 없는_값은_0이_아니라_null이고_어느_값이_왜_없는지_남긴다() {
		Map<String, Object> row = history(build(fin(2025, false, 0L, new Owned(50L, null), new Owned(1100L, 1000L), null, 0L))).getFirst();
		assertEquals(0L, row.get("operatingIncome"));
		assertEquals(0L, row.get("capex"));
		assertNull(row.get("cfo"));
		assertNull(row.get("netIncomeControlling"));
		assertEquals(List.of(obj("field", "netIncomeControlling", "reasonCode", "ATTRIBUTION_MISSING"), obj("field", "cfo", "reasonCode", "VALUE_MISSING")),
				row.get("missing"));
	}

	@Test
	void 전체_순이익도_없으면_지배주주_값은_귀속이_아니라_값이_없는_것이다() {
		Map<String, Object> row = history(build(fin(2025, false, 1L, new Owned(null, null), new Owned(1100L, 1000L), 1L, 1L))).getFirst();
		assertEquals(List.of(obj("field", "netIncome", "reasonCode", "VALUE_MISSING"), obj("field", "netIncomeControlling", "reasonCode", "VALUE_MISSING")),
				row.get("missing"));
	}

	@Test
	void 별도_재무_연도는_표시하고_지배주주_값이_없는_것을_결측으로_세지_않는다() {
		List<Map<String, Object>> rows = history(build(fin(2025, 90, 50),
				fin(2024, true, 80L, new Owned(40L, null), new Owned(900L, null), 20L, 10L)));
		assertEquals("SEPARATE", rows.get(1).get("consolidation"));
		assertNull(rows.get(1).get("equityControlling"));
		assertEquals(List.of(), rows.get(1).get("missing"));
	}

	@Test
	void 연도별_값으로_다시_계산하면_5년_지표와_같다() {
		Map<String, Object> built = build(fin(2025, 90, 50), fin(2024, 80, -40), fin(2023, -70, 60), fin(2022, 60, 30), fin(2021, 50, 20));
		List<Map<String, Object>> rows = history(built);
		assertEquals(5, rows.size());
		double margin = rows.stream().mapToDouble(r -> (double) at(r, "operatingIncome") / at(r, "revenue")).average().orElseThrow();
		assertEquals(PriceHistory.ratio(margin), value(built, "OPERATING_MARGIN_5Y_AVG"));
		assertEquals(PriceHistory.ratio(1200 / longs(rows, "netIncomeControlling").average().orElseThrow()), value(built, "PER_NORMALIZED_5Y"));
		assertEquals(PriceHistory.ratio((double) longs(rows, "cfo").sum() / longs(rows, "netIncome").sum()), value(built, "CFO_TO_NET_INCOME_5Y"));
		assertEquals(longs(rows, "operatingIncome").filter(v -> v > 0).count(), value(built, "OPERATING_PROFIT_YEARS_5Y"));
		assertEquals(rows.stream().filter(r -> at(r, "cfo") - at(r, "capex") > 0).count(), value(built, "FCF_POSITIVE_YEARS_5Y"));
	}

	private static long at(Map<String, Object> row, String field) {
		return (Long) row.get(field);
	}

	private static LongStream longs(List<Map<String, Object>> rows, String field) {
		return rows.stream().mapToLong(r -> at(r, field));
	}

	private static Object value(Map<String, Object> built, String name) {
		return MetricsTest.metric(built, "screeningMetrics", name).get("value");
	}

	@Test
	void 행마다_실제로_읽은_사업보고서를_출처로_잇는다() {
		Statement now = statement("thstrm_amount", "frmtrm_amount"), old = statement("bfefrmtrm_amount");
		List<Fin> years = new ArrayList<>();
		Map<String, String> readFrom = new HashMap<>();
		ValuationService.addYears(years, readFrom, "S1", new Period(2025, 12), now,
				new String[][] {{"thstrm_amount", "0"}, {"frmtrm_amount", "1"}, {"bfefrmtrm_amount", "2"}});
		ValuationService.addYears(years, readFrom, "S2", new Period(2025, 12), old, new String[][] {{"bfefrmtrm_amount", "4"}});
		List<Map<String, Object>> rows = Metrics.annualHistory(years);
		assertEquals(List.of("FY2025", "FY2024", "FY2021"), rows.stream().map(r -> r.get("period")).toList());
		assertEquals(obj("/sections/valuation/annualHistory/0", List.of("S1"), "/sections/valuation/annualHistory/1", List.of("S1"),
				"/sections/valuation/annualHistory/2", List.of("S2")), ValuationService.historySources(rows, readFrom));
	}

	/** 준 열에만 매출이 있는 재무제표 */
	private static Statement statement(String... fields) {
		Map<String, String> row = new HashMap<>(Map.of("sj_div", "IS", "account_id", "ifrs-full_Revenue", "account_nm", "매출액"));
		for (String f : fields) {
			row.put(f, "100");
		}
		return new Statement(List.of(row));
	}
}
