package com.buffetttest.data.valuation;

import static com.buffetttest.data.JsonDoc.obj;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.buffetttest.data.krx.PriceHistory.Day;

/** 상장 보유지분 시가: 검증한 수량 × 기준일 종가 (A09-04) */
class HoldingsValuationTest {

	private static final String JUNE = "2026-06-30", FRIDAY = "2026-12-18";

	private static Map<String, Object> item(String code, Long shares) {
		return obj("name", "회사" + code, "stockCode", code, "shares", shares, "sharesReported", 7L, "marketValue", null);
	}

	private static Day day(String date, long close, long change) {
		return new Day(date, close, change, 10, 1000);
	}

	/** 6월 말부터 기준일까지 평범하게 거래된 종목 */
	private static List<Day> steady(long close) {
		return List.of(day("20260630", close - 10, 0), day("20260701", close - 5, 5), day("20261218", close, 5));
	}

	private static Map<String, Object> value(Long marketCap, Map<String, List<Day>> prices, Map<?, ?>... items) {
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> list = (List<Map<String, Object>>) (List<?>) List.of(items);
		return HoldingsValuation.value(list, JUNE, FRIDAY, marketCap, code -> prices.getOrDefault(code, List.of()));
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> first(Map<String, Object> section) {
		return ((List<Map<String, Object>>) section.get("items")).getFirst();
	}

	@Test
	void 수량에_기준일_종가를_곱하고_합계를_시가총액으로_나눈다() {
		Map<String, Object> v = value(1_000_000L, Map.of("A", steady(500), "B", steady(100)), item("A", 300L), item("B", 1000L));
		assertEquals(150_000L, first(v).get("marketValue"));
		assertFalse(first(v).containsKey("reasonCode"));
		assertEquals(250_000L, v.get("marketValueTotal"));
		assertEquals(new BigDecimal("0.25"), v.get("marketValueToMarketCap"));
		assertEquals(2, v.get("valuedCount"));
		assertEquals(0, v.get("missingCount"));
		assertEquals(JUNE, v.get("sharesAsOf"));
		assertEquals(FRIDAY, v.get("priceDate"));
	}

	@Test
	void 일부가_빠지면_있는_것만_더하고_빠진_건수와_사유를_남긴다() {
		Map<String, Object> v = value(1_000_000L, Map.of("A", steady(500), "B", steady(100)), item("B", null), item("A", 300L));
		assertNull(first(v).get("marketValue"));
		assertEquals("SHARES_UNVERIFIED", first(v).get("reasonCode"));
		assertEquals(150_000L, v.get("marketValueTotal"));
		assertEquals(1, v.get("valuedCount"));
		assertEquals(1, v.get("missingCount"));
	}

	@Test
	void 모두_빠지면_합계와_비율은_0이_아니라_null이다() {
		Map<String, Object> v = value(1_000_000L, Map.of(), item("A", null), item("B", 10L));
		assertTrue(v.containsKey("marketValueTotal") && v.containsKey("marketValueToMarketCap"));
		assertNull(v.get("marketValueTotal"));
		assertNull(v.get("marketValueToMarketCap"));
		assertEquals(0, v.get("valuedCount"));
		assertEquals(2, v.get("missingCount"));
	}

	@Test
	void 기준일_종가가_없으면_더_오래된_종가로_대신하지_않는다() {
		Map<String, Object> v = value(1_000_000L, Map.of("A", List.of(day("20260630", 500, 0), day("20261217", 500, 0))), item("A", 300L));
		assertNull(first(v).get("marketValue"));
		assertEquals("PRICE_MISSING", first(v).get("reasonCode"));
	}

	@Test
	void 수량_기준일_뒤에_분할이나_병합이_있으면_확인_불가다() {
		// 5대 1 분할: 1,000원 → 기준가 200원. 2대 1 병합: 1,000원 → 기준가 2,000원
		List<Day> split = List.of(day("20260630", 1000, 0), day("20260803", 210, 10), day("20261218", 210, 0));
		List<Day> merged = List.of(day("20260630", 1000, 0), day("20260803", 2100, 100), day("20261218", 2100, 0));
		for (List<Day> prices : List.of(split, merged)) {
			Map<String, Object> v = value(1_000_000L, Map.of("A", prices), item("A", 300L));
			assertNull(first(v).get("marketValue"));
			assertEquals("SHARE_COUNT_CHANGED", first(v).get("reasonCode"));
			assertNull(v.get("marketValueTotal"));
		}
	}

	@Test
	void 수량_기준일까지의_분할은_이미_수량에_들어_있어_계산한다() {
		List<Day> prices = List.of(day("20260629", 1000, 0), day("20260630", 210, 10), day("20261218", 220, 10));
		assertEquals(66_000L, value(1_000_000L, Map.of("A", prices), item("A", 300L)).get("marketValueTotal"));
	}

	@Test
	void 가격이_크게_올라도_기준가가_이어지면_분할이_아니다() {
		List<Day> prices = List.of(day("20260630", 1000, 0), day("20260701", 1300, 300), day("20261218", 1300, 0));
		assertEquals(390_000L, value(1_000_000L, Map.of("A", prices), item("A", 300L)).get("marketValueTotal"));
	}

	@Test
	void 기준가가_조금_바뀌는_소규모_유상증자는_분할로_보지_않는다() {
		// 삼성바이오로직스 2026-10-02: 기준가가 0.8% 낮아졌지만 보유 주식 수는 그대로다
		List<Day> prices = List.of(day("20260630", 10_000, 0), day("20261002", 9_923, 0), day("20261218", 9_923, 0));
		assertEquals(2_976_900L, value(1_000_000L, Map.of("A", prices), item("A", 300L)).get("marketValueTotal"));
		// 20% 무상증자는 확인 불가
		List<Day> bonus = List.of(day("20260630", 12_000, 0), day("20261002", 10_000, 0), day("20261218", 10_000, 0));
		assertEquals("SHARE_COUNT_CHANGED", first(value(1_000_000L, Map.of("A", bonus), item("A", 300L))).get("reasonCode"));
	}

	@Test
	void 시가총액이_없으면_비율만_null이다() {
		for (Long cap : new Long[] {null, 0L}) {
			Map<String, Object> v = value(cap, Map.of("A", steady(500)), item("A", 300L));
			assertEquals(150_000L, v.get("marketValueTotal"));
			assertNull(v.get("marketValueToMarketCap"));
		}
	}

	static Map<String, Object> elements(String presence, List<Map<String, Object>> items) {
		return obj("sources", List.of(obj("sourceId", "S1", "kind", "DART_REPORT", "versionId", "q3", "periodEnd", "2026-09-30"),
						obj("sourceId", "S2", "kind", "DART_REPORT", "versionId", "h1", "periodEnd", JUNE)),
				"sections", obj("listedHoldings", obj("evidenceId", "E15", "sourceIds", List.of("S2"), "presence", presence,
						"items", items, "marketValueToMarketCap", null)));
	}

	private static Map<String, Object> valuation() {
		return obj("asOf", "2026-12-19T09:00:00+09:00", "priceDate", FRIDAY,
				"sections", obj("valuation", obj("marketCap", 1_000_000L)));
	}

	@Test
	@SuppressWarnings("unchecked")
	void 스냅샷_절은_보고서와_KRX_출처를_모두_연결한다() {
		Map<String, Object> part = HoldingsValuation.part(elements("PRESENT", List.of(item("A", 300L))), valuation(), (sharesAsOf, priceDate) -> code -> steady(500));
		List<Map<String, Object>> sources = (List<Map<String, Object>>) part.get("sources");
		assertEquals(List.of("h1", "krx-daily-20261218"), sources.stream().map(s -> s.get("versionId")).toList());
		Map<String, Object> krx = sources.getLast();
		assertEquals("KRX_PRICE", krx.get("kind"));
		String availableBy = (String) ((Map<String, Object>) krx.get("availability")).get("availableBy");
		assertFalse(OffsetDateTime.parse(availableBy).isAfter(OffsetDateTime.parse("2026-12-19T09:00:00+09:00")));
		Map<String, Object> section = (Map<String, Object>) ((Map<String, Object>) part.get("sections")).get("listedHoldings");
		assertEquals(JUNE, section.get("sharesAsOf")); // 최근 보고서(9월 말)가 아니라 보유 현황 보고서의 기간 말
		assertEquals(150_000L, section.get("marketValueTotal"));
		List<String> both = List.of("S2", (String) krx.get("sourceId"));
		assertEquals(both, section.get("sourceIds"));
		Map<String, Object> fields = (Map<String, Object>) part.get("fieldSources");
		for (String f : List.of("items/0/marketValue", "marketValueTotal", "marketValueToMarketCap", "valuedCount", "missingCount")) {
			assertEquals(both, fields.get("/sections/listedHoldings/" + f), f);
		}
		assertFalse(fields.containsKey("/sections/listedHoldings/items/0/reasonCode")); // 값이 있어 사유가 없다
		assertEquals(List.of(krx.get("sourceId")), fields.get("/sections/listedHoldings/priceDate"));
	}

	@Test
	void 보유지분이_없는_기업은_절을_바꾸지_않는다() {
		assertNull(HoldingsValuation.part(elements("NONE", List.of()), valuation(), (sharesAsOf, priceDate) -> code -> steady(500)));
		assertNull(HoldingsValuation.part(elements("NOT_FOUND", List.of()), valuation(), (sharesAsOf, priceDate) -> code -> steady(500)));
	}
}
