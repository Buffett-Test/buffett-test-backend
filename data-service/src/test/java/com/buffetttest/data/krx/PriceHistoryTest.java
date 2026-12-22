package com.buffetttest.data.krx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import com.buffetttest.data.krx.PriceHistory.Day;


class PriceHistoryTest {

	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

	private static BigDecimal d(String s) {
		return new BigDecimal(s);
	}

	@Test
	void 기준가가_바뀐_날로_과거_종가를_수정한다() {
		// 2:1 분할: 전날 100, 분할일 기준가 50 → 종가 55(대비 +5). 현금배당은 반영하지 않는다
		List<Day> h = List.of(new Day("20261216", 100, 0, 1, 100), new Day("20261217", 55, 5, 2, 200),
				new Day("20261218", 55, 0, 0, 200));
		assertEquals(List.of(50.0, 55.0, 55.0), PriceHistory.adjusted(h));
		Map<String, Object> s = PriceHistory.section(h, "20261218");
		assertEquals(List.of(Map.of("date", "2026-12-17", "factor", d("0.5"))), s.get("adjustments"));
	}

	@Test
	void 수익률은_기간_전_마지막_거래일_수정종가와_비교하고_자료가_모자라면_null() {
		List<Day> h = List.of(new Day("20261117", 90, 0, 10, 1000), new Day("20261118", 100, 10, 10, 1000),
				new Day("20261217", 105, 5, 10, 1000), new Day("20261218", 110, 5, 10, 1000));
		Map<String, Object> s = PriceHistory.section(h, "20261218");
		@SuppressWarnings("unchecked")
		Map<String, Object> r = (Map<String, Object>) s.get("returns");
		assertEquals(d("0.1"), r.get("m1")); // 11/18 100 → 110
		assertNull(r.get("m3"));
		assertNull(r.get("y5"));
		assertEquals(d("0"), s.get("fromHigh5y"));
		assertEquals(d("0.222222"), s.get("fromLow5y")); // 110 / 90 - 1
	}

	@Test
	void 변동성은_스무_거래일이_넘어야_계산하고_상대_거래량은_최근_20일_회전율_평균_대비_1년() {
		List<Day> h = new ArrayList<>();
		LocalDate day = LocalDate.of(2026, 11, 1);
		for (int i = 0; i < 40; i++) {
			long close = i % 2 == 0 ? 100 : 110;
			h.add(new Day(day.plusDays(i).format(YMD), close, close - (i % 2 == 0 ? 110 : 100), i < 20 ? 10 : 30, 1000));
		}
		Map<String, Object> s = PriceHistory.section(h, h.getLast().date());
		@SuppressWarnings("unchecked")
		Map<String, Object> v = (Map<String, Object>) s.get("volatility");
		// 일간 로그수익률 ±ln(1.1) 교대 → 표본표준편차 × √252
		double expected = Math.log(1.1) * Math.sqrt(40.0 / 39) * Math.sqrt(252);
		assertEquals(expected, ((BigDecimal) v.get("y1")).doubleValue(), 1e-6);
		assertEquals(d("1.5"), s.get("relativeVolume")); // 최근 20일 30 ÷ 40일 평균 20
		assertEquals(0L, s.get("zeroVolumeDays5"));
	}

	@Test
	void 기준일_시세가_없으면_만들지_않는다() {
		List<Day> h = List.of(new Day("20261217", 100, 0, 1, 100));
		assertThrows(IllegalArgumentException.class, () -> PriceHistory.section(h, "20261218"));
	}

	// 12/14(월)~12/18(금) 5거래일. 12/15·12/16 거래정지는 종가가 전일과 같고 거래량 0으로 온다
	private static final List<Day> RECENT = List.of(new Day("20261211", 100, 0, 5, 100), new Day("20261214", 100, 0, 5, 100),
			new Day("20261215", 100, 0, 0, 100), new Day("20261216", 100, 0, 0, 100), new Day("20261217", 100, 0, 3, 100),
			new Day("20261218", 100, 0, 3, 100));

	@Test
	void 최근_5거래일만_다_받았으면_거래량_0일_수를_준다() {
		// 5년 구간 앞쪽이 비어 있어도 최근 5거래일(12/14~12/18)에 받지 않은 평일이 없으면 판정한다
		assertEquals(2L, PriceHistory.zeroVolumeDays5(RECENT, "20261218",
				(from, to) -> from.equals(LocalDate.of(2026, 12, 14)) && to.equals(LocalDate.of(2026, 12, 18)) ? 0 : 99));
	}

	@Test
	void 최근_5거래일에_받지_않은_날이_있으면_판정하지_않는다() {
		assertNull(PriceHistory.zeroVolumeDays5(RECENT, "20261218", (from, to) -> 1));
		// 5거래일이 안 쌓였거나 기준일 시세가 없어도 판정 불가
		assertNull(PriceHistory.zeroVolumeDays5(RECENT.subList(2, 6), "20261218", (from, to) -> 0));
		assertNull(PriceHistory.zeroVolumeDays5(RECENT.subList(0, 5), "20261218", (from, to) -> 0));
	}
}
