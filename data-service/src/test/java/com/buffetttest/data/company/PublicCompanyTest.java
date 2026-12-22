package com.buffetttest.data.company;

import static com.buffetttest.data.dart.Elements.obj;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class PublicCompanyTest {

	static Map<String, Object> row(String period, String type, Long revenue, Long op, Long niOwn, Long ni, Long liab, Long eq, Long eqOwn) {
		Map<String, Object> r = new HashMap<>();
		r.putAll(Map.of("period", period, "periodType", type));
		r.put("revenue", revenue);
		r.put("operatingIncome", op);
		r.put("netIncomeControlling", niOwn);
		r.put("netIncome", ni);
		r.put("totalLiabilities", liab);
		r.put("totalEquity", eq);
		r.put("equityControlling", eqOwn);
		return r;
	}

	@Test
	void ROE는_연간_행에서_직전_사업연도와_평균한_지배주주_자본으로() {
		List<Map<String, Object>> ratios = PublicCompany.ratios(List.of(
				row("2026Q3", "CUMULATIVE", 1000L, 100L, 50L, 60L, 300L, 1000L, 900L),
				row("FY2025", "FY", 2000L, 300L, 90L, 100L, 400L, 1100L, 1000L),
				row("FY2024", "FY", 0L, 10L, 70L, 80L, 200L, 900L, 800L)));
		assertEquals(List.of(
				obj("period", "2026Q3", "periodType", "CUMULATIVE", "roe", null, "operatingMargin", new BigDecimal("0.1"), "debtRatio", new BigDecimal("0.3")),
				obj("period", "FY2025", "periodType", "FY", "roe", new BigDecimal("0.1"), "operatingMargin", new BigDecimal("0.15"),
						"debtRatio", new BigDecimal("0.363636")),
				// 직전 연도 없음 → ROE 없음, 매출 0 → 영업이익률 없음
				obj("period", "FY2024", "periodType", "FY", "roe", null, "operatingMargin", null, "debtRatio", new BigDecimal("0.222222"))),
				ratios);
	}

	@Test
	void 지배주주_값이_없으면_전체_순이익과_자본으로() {
		List<Map<String, Object>> ratios = PublicCompany.ratios(List.of(
				row("FY2025", "FY", null, null, null, 120L, null, 1300L, null),
				row("FY2024", "FY", null, null, null, 80L, null, 1100L, null)));
		assertEquals(new BigDecimal("0.1"), ratios.get(0).get("roe"));
		assertEquals(null, ratios.get(0).get("debtRatio"));
	}

	@Test
	void 공개용은_핵심재무_주주환원_감사의견_최대주주와_보고서_링크만() {
		Map<String, Object> elements = obj("companyId", "005930", "baseDate", "20261212", "basis", Map.of("consolidation", "CONSOLIDATED"),
				"sources", List.of(obj("sourceId", "S1", "kind", "DART_REPORT", "versionId", "2026", "reportType", "Q3", "rceptNo", "2026",
						"periodEnd", "2026-09-30", "publishedAt", "2026-11-14", "availability", Map.of("method", "SOURCE_RECORD"), "url", "u")),
				"fieldSources", Map.of(), "issues", List.of(), "excerpts", List.of(Map.of("text", "원문")),
				"sections", obj("coreFinancials", obj("evidenceId", "E01", "rows", List.of(row("FY2025", "FY", 10L, 1L, 1L, 1L, 1L, 2L, 2L))),
						"shareholderReturns", obj("evidenceId", "E03", "dividends", List.of()), "audit", obj("evidenceId", "E09", "presence", "PRESENT"),
						"governance", obj("evidenceId", "E12", "sourceIds", List.of("S1"), "largestHolder", Map.of("name", "가")), "listedHoldings", Map.of("x", 1)));
		Map<String, Object> out = PublicCompany.of(elements, Map.of("name", "삼성전자", "market", "KOSPI"));
		assertEquals(List.of("stockCode", "name", "market", "baseDate", "basis", "sources", "coreFinancials", "ratios", "shareholderReturns", "audit", "governance"),
				List.copyOf(out.keySet()));
		assertEquals(List.of(obj("sourceId", "S1", "reportType", "Q3", "periodEnd", "2026-09-30", "publishedAt", "2026-11-14", "url", "u")),
				out.get("sources"));
		assertEquals(Map.of("largestHolder", Map.of("name", "가")), out.get("governance"));
		String text = out.toString();
		assertFalse(text.contains("evidenceId") || text.contains("sourceIds") || text.contains("listedHoldings") || text.contains("원문"));
	}

	@Test
	void 목록용_비율은_가장_최근_사업연도_행() {
		List<Map<String, Object>> ratios = List.of(
				obj("period", "2026Q3", "periodType", "CUMULATIVE", "roe", null, "operatingMargin", new BigDecimal("0.5"), "debtRatio", null),
				obj("period", "FY2025", "periodType", "FY", "roe", new BigDecimal("0.1"), "operatingMargin", new BigDecimal("0.13"), "debtRatio", null),
				obj("period", "FY2024", "periodType", "FY", "roe", null, "operatingMargin", new BigDecimal("0.1"), "debtRatio", null));
		assertEquals(ratios.get(1), PublicCompany.latestAnnual(ratios));
		assertEquals(null, PublicCompany.latestAnnual(ratios.subList(0, 1)));
	}
}
