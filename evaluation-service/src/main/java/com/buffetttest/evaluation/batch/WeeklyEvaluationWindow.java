package com.buffetttest.evaluation.batch;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.IsoFields;

public record WeeklyEvaluationWindow(LocalDate evaluationSunday) {

	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	public WeeklyEvaluationWindow {
		if (evaluationSunday.getDayOfWeek() != DayOfWeek.SUNDAY) {
			throw new IllegalArgumentException("Weekly evaluation date must be a Sunday in KST");
		}
	}

	/** The Friday close of the week (decision record §36); the data service moves a holiday to the previous trading day. */
	public LocalDate requestedPriceDate() {
		return evaluationSunday.minusDays(2);
	}

	public OffsetDateTime asOf() {
		return atNine(evaluationSunday.minusDays(1));
	}

	public OffsetDateTime evaluationAt() {
		return atNine(evaluationSunday);
	}

	public OffsetDateTime publicationCutoff() {
		return atNine(evaluationSunday.plusDays(1));
	}

	/** ISO week of the evaluation Sunday, e.g. 2026-W51 for 2026-12-20 (architecture examples). */
	public String batchId() {
		return "%d-W%02d".formatted(evaluationSunday.get(IsoFields.WEEK_BASED_YEAR),
				evaluationSunday.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
	}

	private static OffsetDateTime atNine(LocalDate date) {
		return date.atTime(9, 0).atZone(KST).toOffsetDateTime();
	}
}
