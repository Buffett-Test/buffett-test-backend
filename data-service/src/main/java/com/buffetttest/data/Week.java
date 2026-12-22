package com.buffetttest.data;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;

/**
 * 주간 배치 기준 시각(결정 기록 15·17·19·36절). asOf = 그 시각 이전 가장 가까운 토요일 09:00 KST,
 * priceDate = 그 주 금요일(휴장이면 Krx.tradingDay로 앞당김. KRX는 다음 날 08:00 공개), baseDate = 금요일(이 날까지 접수된 정기보고서 사용)
 */
public record Week(OffsetDateTime asOf, String priceDate, String baseDate) {

	public static final ZoneId KST = ZoneId.of("Asia/Seoul");
	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

	public static Week of(ZonedDateTime now) {
		ZonedDateTime k = now.withZoneSameInstant(KST);
		ZonedDateTime sat = k.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY)).with(LocalTime.of(9, 0));
		if (sat.isAfter(k)) {
			sat = sat.minusWeeks(1);
		}
		return new Week(sat.toOffsetDateTime(), sat.toLocalDate().minusDays(1).format(YMD), sat.toLocalDate().minusDays(1).format(YMD));
	}
}
