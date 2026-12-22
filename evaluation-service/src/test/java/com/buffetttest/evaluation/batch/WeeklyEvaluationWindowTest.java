package com.buffetttest.evaluation.batch;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

class WeeklyEvaluationWindowTest {

	@Test
	void batchIdIsTheIsoWeekOfTheEvaluationSunday() {
		assertEquals("2026-W51", new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20")).batchId());
		assertEquals("2027-W01", new WeeklyEvaluationWindow(LocalDate.parse("2027-01-10")).batchId());
		assertEquals("2026-W53", new WeeklyEvaluationWindow(LocalDate.parse("2027-01-03")).batchId());
	}
}
