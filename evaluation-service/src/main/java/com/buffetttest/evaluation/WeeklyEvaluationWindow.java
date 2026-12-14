package com.buffetttest.evaluation;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

record WeeklyEvaluationWindow(LocalDate evaluationSunday) {

	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	WeeklyEvaluationWindow {
		if (evaluationSunday.getDayOfWeek() != DayOfWeek.SUNDAY) {
			throw new IllegalArgumentException("Weekly evaluation date must be a Sunday in KST");
		}
	}

	/** The Friday close of the week (decision record §36); the data service moves a holiday to the previous trading day. */
	LocalDate requestedPriceDate() {
		return evaluationSunday.minusDays(2);
	}

	OffsetDateTime asOf() {
		return atNine(evaluationSunday.minusDays(1));
	}

	OffsetDateTime evaluationAt() {
		return atNine(evaluationSunday);
	}

	OffsetDateTime publicationCutoff() {
		return atNine(evaluationSunday.plusDays(1));
	}

	private static OffsetDateTime atNine(LocalDate date) {
		return date.atTime(9, 0).atZone(KST).toOffsetDateTime();
	}
}
