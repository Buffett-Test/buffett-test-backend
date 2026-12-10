package com.buffetttest.data.krx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.Map;

import org.junit.jupiter.api.Test;

class KrxTest {

	@Test
	void 빈_응답은_다음_평일_08시가_지났으면_휴장일() {
		// 2026-12-31(목) 연말 휴장. 다음 평일은 2027-01-01(금)
		assertFalse(Krx.published("20261231", LocalDateTime.of(2027, 1, 1, 7, 59)));
		assertTrue(Krx.published("20261231", LocalDateTime.of(2027, 1, 1, 8, 0)));
		// 금요일 시세는 월요일 08:00 공개
		assertFalse(Krx.published("20261218", LocalDateTime.of(2026, 12, 19, 9, 0)));
		assertTrue(Krx.published("20261218", LocalDateTime.of(2026, 12, 21, 8, 0)));
	}

	@Test
	void 요청한_날이_휴장이면_직전_거래일() {
		// 값: 그날 받은 행 수(0은 휴장), null은 아직 모름(공개 전)
		Map<String, Integer> rows = new java.util.HashMap<>(Map.of("20261231", 0, "20261230", 2500));
		assertEquals("20261230", Krx.lastTradingDay("20261231", rows::get));
		assertEquals("20261230", Krx.lastTradingDay("20261230", rows::get));
		// 주말은 건너뛴다
		rows.put("20261227", null);
		rows.put("20261226", null);
		assertEquals("20261230", Krx.lastTradingDay("20261230", rows::get));
	}

	@Test
	void 아직_공개_전이면_거래일을_정하지_않는다() {
		assertNull(Krx.lastTradingDay("20261217", d -> null));
		// 전날이 거래일이어도 요청한 날이 공개 전이면 전날로 넘어가지 않는다(넘어가면 목요일 종가 대신 수요일 종가가 됨)
		assertNull(Krx.lastTradingDay("20261217", d -> d.equals("20261216") ? 2500 : null));
	}
}
