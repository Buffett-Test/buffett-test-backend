package com.buffetttest.data.ecos;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class MacroTest {

	static Map<String, String> row(String time, String value) {
		return Map.of("TIME", time, "DATA_VALUE", value);
	}

	static final LocalDate AS_OF = LocalDate.of(2026, 12, 19);

	@Test
	void 마감일_전에_끝난_관측만_쓰고_퍼센트는_소수_비율로() {
		Map<String, List<Map<String, String>>> got = Map.of(
				"BASE_RATE", List.of(row("202611", "2.5"), row("202612", "2.25")), // 12월은 아직 끝나지 않음
				"KTB_3Y", List.of(row("20261217", "3.701"), row("20261218", "3.693"), row("20261219", "9.9")), // 기준일 당일 제외
				"USD_KRW", List.of(row("20261218", "1333.7")),
				"GDP_QOQ", List.of(row("2026Q2", "0.6"), row("2026Q3", "-0.2"), row("2026Q4", "9")));
		List<Map<String, Object>> items = Macro.items(got, AS_OF);
		assertEquals(List.of(
				Map.of("name", "기준금리", "value", new BigDecimal("0.025"), "unit", "RATIO", "period", "2026-11"),
				Map.of("name", "국고채 3년 금리", "value", new BigDecimal("0.03693"), "unit", "RATIO", "period", "2026-12-18"),
				Map.of("name", "원/달러 환율", "value", new BigDecimal("1333.7"), "unit", "KRW_PER_USD", "period", "2026-12-18"),
				Map.of("name", "GDP 성장률(실질, 계절조정 전기비)", "value", new BigDecimal("-0.002"), "unit", "RATIO", "period", "2026Q3")),
				items);
	}

	@Test
	void 소비자물가_상승률은_전년_동월_지수_대비() {
		Map<String, List<Map<String, String>>> got = Map.of("CPI", List.of(row("202510", "110"), row("202511", "100"),
				row("202610", "111"), row("202611", "102.5"), row("202612", "200")));
		assertEquals(List.of(Map.of("name", "소비자물가 상승률(전년 동월 대비)", "value", new BigDecimal("0.025"), "unit", "RATIO", "period", "2026-11")),
				Macro.items(got, AS_OF));
	}

	@Test
	void 전년_동월_지수가_없으면_물가_항목을_뺀다() {
		assertEquals(List.of(), Macro.items(Map.of("CPI", List.of(row("202611", "102.5"))), AS_OF));
	}

	@Test
	void 공개용_추이는_기준일_전_1년_관측이고_물가는_전년_동월_대비() {
		Map<String, List<Map<String, String>>> got = Map.of(
				"BASE_RATE", List.of(row("202511", "3"), row("202512", "2.75"), row("202611", "2.5"), row("202612", "2.25")),
				"CPI", List.of(row("202510", "100"), row("202610", "102"), row("202511", "100"), row("202611", "103"), row("202612", "200")));
		List<Map<String, Object>> series = Macro.history(got, AS_OF);
		assertEquals(List.of(
				Map.of("key", "BASE_RATE", "name", "기준금리", "unit", "RATIO", "points", List.of(
						Map.of("period", "2025-12", "value", new BigDecimal("0.0275")), Map.of("period", "2026-11", "value", new BigDecimal("0.025")))),
				Map.of("key", "KTB_3Y", "name", "국고채 3년 금리", "unit", "RATIO", "points", List.of()), // 값이 없어도 지표는 남김
				Map.of("key", "USD_KRW", "name", "원/달러 환율", "unit", "KRW_PER_USD", "points", List.of()),
				Map.of("key", "CPI", "name", "소비자물가 상승률(전년 동월 대비)", "unit", "RATIO", "points", List.of(
						Map.of("period", "2026-10", "value", new BigDecimal("0.02")), Map.of("period", "2026-11", "value", new BigDecimal("0.03")))),
				Map.of("key", "GDP_QOQ", "name", "GDP 성장률(실질, 계절조정 전기비)", "unit", "RATIO", "points", List.of())),
				series);
	}

	static Macro.Series series(String key) {
		return Macro.SERIES.stream().filter(s -> s.key().equals(key)).findFirst().orElseThrow();
	}

	/** 66번 이슈 기준: 받은 시각이 아니라 공개된 시각 */
	@Test
	void 가용_시각은_지표마다_공개되는_날이다() {
		assertEquals("2026-12-19T00:00:00+09:00", Macro.availableBy(series("KTB_3Y"), "20261218"));
		assertEquals("2026-12-19T00:00:00+09:00", Macro.availableBy(series("USD_KRW"), "20261218"));
		assertEquals("2026-12-01T00:00:00+09:00", Macro.availableBy(series("BASE_RATE"), "202611"));
		assertEquals("2026-12-07T00:00:00+09:00", Macro.availableBy(series("CPI"), "202611"));
		assertEquals("2027-02-01T00:00:00+09:00", Macro.availableBy(series("GDP_QOQ"), "2026Q4"));
		assertEquals("2026-11-01T00:00:00+09:00", Macro.availableBy(series("GDP_QOQ"), "2026Q3"));
	}

	@Test
	void 마감_뒤에_받아_아직_공개_전인_값이_있어도_공개된_최신_값을_쓴다() {
		Map<String, List<Map<String, String>>> got = Map.of(
				"BASE_RATE", List.of(row("202611", "3.25"), row("202612", "3")),
				"CPI", List.of(row("202511", "100"), row("202512", "100"), row("202611", "102"), row("202612", "109")),
				"GDP_QOQ", List.of(row("2026Q3", "1.1"), row("2026Q4", "9")));
		// 2027-01-02(토) 마감: 12월 물가(1/7)와 4분기 성장률(2/1)은 아직 공개 전
		assertEquals(List.of("2026-12", "2026-11", "2026Q3"),
				Macro.items(got, LocalDate.of(2027, 1, 2)).stream().map(it -> it.get("period")).toList());
		assertEquals(List.of("2026-12", "2026-12", "2026Q3"),
				Macro.items(got, LocalDate.of(2027, 1, 7)).stream().map(it -> it.get("period")).toList());
		assertEquals(List.of("2026-12", "2026-12", "2026Q4"),
				Macro.items(got, LocalDate.of(2027, 2, 1)).stream().map(it -> it.get("period")).toList());
	}
}
