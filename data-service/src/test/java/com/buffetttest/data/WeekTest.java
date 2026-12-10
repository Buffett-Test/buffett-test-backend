package com.buffetttest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.OffsetDateTime;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

class WeekTest {

	static Week at(String kst) {
		return Week.of(ZonedDateTime.parse(kst + "+09:00[Asia/Seoul]"));
	}

	@Test
	void 토요일_09시_작업은_그날_마감_목요일_종가_금요일까지_공시() {
		Week w = at("2026-12-19T09:00:03");
		assertEquals(OffsetDateTime.parse("2026-12-19T09:00:00+09:00"), w.asOf());
		assertEquals("20261217", w.priceDate());
		assertEquals("20261218", w.baseDate());
	}

	@Test
	void 마감_전이나_주중에_돌리면_직전_토요일_마감() {
		assertEquals(OffsetDateTime.parse("2026-12-12T09:00:00+09:00"), at("2026-12-19T08:59:59").asOf());
		assertEquals(OffsetDateTime.parse("2026-12-12T09:00:00+09:00"), at("2026-12-16T15:00:00").asOf());
		assertEquals("20261210", at("2026-12-16T15:00:00").priceDate());
	}

	@Test
	void UTC로_받아도_KST_기준으로_계산() {
		// 2026-12-19 00:30Z = 09:30 KST 토요일
		Week w = Week.of(ZonedDateTime.parse("2026-12-19T00:30:00Z"));
		assertEquals(OffsetDateTime.parse("2026-12-19T09:00:00+09:00"), w.asOf());
		assertEquals("+09:00", w.asOf().getOffset().getId());
	}
}
