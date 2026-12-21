package com.buffetttest.data.dart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.time.LocalDate;
import java.time.OffsetDateTime;

import org.junit.jupiter.api.Test;

class ValuationControllerTest {

	@Test
	void 금요일_종가의_가용_시각은_토요일_08시라_토요일_09시_마감에_쓸_수_있다() {
		String availableBy = ValuationController.priceAvailableBy(LocalDate.of(2026, 12, 18));
		assertEquals("2026-12-19T08:00:00+09:00", availableBy);
		assertFalse(OffsetDateTime.parse(availableBy).isAfter(OffsetDateTime.parse("2026-12-19T09:00:00+09:00")));
	}

	@Test
	void 금요일이_휴장이면_목요일_종가의_다음_날_08시() {
		assertEquals("2026-10-09T08:00:00+09:00", ValuationController.priceAvailableBy(LocalDate.of(2026, 10, 8)));
	}
}
