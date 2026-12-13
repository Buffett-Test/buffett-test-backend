package com.buffetttest.data.krx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.buffetttest.data.krx.PriceHistory.Day;

class RelativeChartTest {

	// 1주차 화·수·금, 2주차 월·금. 주마다 마지막 거래일만 점으로 쓴다
	static final List<String> DATES = List.of("20261201", "20261202", "20261204", "20261207", "20261211");

	/** 날짜별 종가. 대비는 전날 종가와의 차이(분할 없음) */
	static List<Day> prices(long... closes) {
		Day[] out = new Day[closes.length];
		for (int i = 0; i < closes.length; i++) {
			long change = i == 0 ? 0 : closes[i] - closes[i - 1];
			out[i] = new Day(DATES.get(i), closes[i], change, 0, 1);
		}
		return List.of(out);
	}

	static final List<Day> FLAT = prices(100, 100, 100, 100, 100);

	Map<String, List<Day>> hist = new LinkedHashMap<>();
	Map<String, String> market = new HashMap<>();
	Map<String, String> sector = new HashMap<>();

	void add(String code, String m, String s, List<Day> days) {
		hist.put(code, days);
		market.put(code, m);
		sector.put(code, s);
	}

	@SuppressWarnings("unchecked")
	List<Map<String, Object>> points(Map<String, Object> chart) {
		return (List<Map<String, Object>>) chart.get("points");
	}

	@Test
	void 주마다_마지막_거래일을_점으로_두고_시작을_1로_둔다() {
		add("A", "KOSPI", "반도체", prices(100, 100, 100, 100, 200));
		add("B", "KOSPI", "철강", FLAT);
		Map<String, Object> c = RelativeChart.build("A", hist, market, sector, "20261211");
		assertEquals(List.of("2026-12-04", "2026-12-11"), points(c).stream().map(p -> p.get("date")).toList());
		assertEquals(new BigDecimal("1"), points(c).get(0).get("stock"));
		assertEquals(new BigDecimal("2"), points(c).get(1).get("stock"));
		assertEquals("시장 평균", c.get("baseline"));
		assertEquals("KOSPI", c.get("market"));
		assertEquals("2026-12-04", c.get("from"));
		assertEquals("2026-12-11", c.get("to"));
	}

	@Test
	void 시장_평균은_같은_시장_종목만_쓰고_해당_종목은_뺀다() {
		add("A", "KOSPI", "반도체", prices(100, 100, 100, 100, 200));
		add("B", "KOSPI", "철강", prices(100, 100, 100, 100, 150)); // 시장 평균 1.5배
		add("C", "KOSDAQ", "철강", prices(100, 100, 100, 100, 400)); // 다른 시장은 무시
		Map<String, Object> c = RelativeChart.build("A", hist, market, sector, "20261211");
		assertEquals(new BigDecimal("1.333333"), points(c).get(1).get("stock"));
	}

	@Test
	void 섹터_선은_다른_종목이_5개_이상일_때만_그린다() {
		add("A", "KOSPI", "반도체", FLAT);
		for (int i = 0; i < 4; i++) {
			add("S" + i, "KOSPI", "반도체", prices(100, 100, 100, 100, 120));
		}
		add("M", "KOSPI", "철강", FLAT);
		Map<String, Object> four = RelativeChart.build("A", hist, market, sector, "20261211");
		assertNull(four.get("sector"));
		assertEquals(false, points(four).get(1).containsKey("sector"));

		add("S4", "KOSPI", "반도체", prices(100, 100, 100, 100, 120));
		Map<String, Object> five = RelativeChart.build("A", hist, market, sector, "20261211");
		assertEquals("반도체", five.get("sector"));
		// 섹터 1.2배, 시장(S0~S4·M 6개) (1.2×5+1)/6 = 7/6배
		assertEquals(new BigDecimal("1.028571"), points(five).get(1).get("sector"));
	}

	@Test
	void 기타_섹터는_섹터_선을_그리지_않는다() {
		add("A", "KOSPI", "기타", FLAT);
		for (int i = 0; i < 6; i++) {
			add("S" + i, "KOSPI", "기타", FLAT);
		}
		assertNull(RelativeChart.build("A", hist, market, sector, "20261211").get("sector"));
	}

	@Test
	void 액면분할은_움직임으로_세지_않는다() {
		add("A", "KOSPI", "반도체", FLAT);
		// 12/7에 2:1 분할: 기준가 50(= 종가 50 − 대비 0)
		add("B", "KOSPI", "철강", List.of(new Day("20261201", 100, 0, 0, 1), new Day("20261202", 100, 0, 0, 1),
				new Day("20261204", 100, 0, 0, 1), new Day("20261207", 50, 0, 0, 2), new Day("20261211", 50, 0, 0, 2)));
		assertEquals(new BigDecimal("1"), points(RelativeChart.build("A", hist, market, sector, "20261211")).get(1).get("stock"));
	}

	@Test
	void 기준일_시세가_없으면_만들지_않는다() {
		add("A", "KOSPI", "반도체", prices(100, 100, 100, 100));
		assertThrows(IllegalArgumentException.class, () -> RelativeChart.build("A", hist, market, sector, "20261211"));
	}
}
