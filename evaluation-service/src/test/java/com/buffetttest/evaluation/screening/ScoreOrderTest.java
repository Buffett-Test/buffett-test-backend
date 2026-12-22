package com.buffetttest.evaluation.screening;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import com.buffetttest.evaluation.screening.WeeklyScreening.Perspective;

/**
 * B10-09 (R13): three percentiles can add up to a different last digit in another order, and {@code Map.of} is
 * iterated in another order each time the JVM starts, so near-equal companies used to swap ranks between runs.
 */
class ScoreOrderTest {

	private static final String MARGIN = "OPERATING_MARGIN_CHANGE_YOY", REVENUE = "REVENUE_GROWTH_YOY",
			QUARTERS = "IMPROVED_QUARTERS_4Q";

	@Test
	void theOrderTheMetricsAreGivenInDoesNotChangeTheAverage() {
		var companies = WeeklyScreeningTest.input(WeeklyScreeningTest.randomUniverse(350, 1), List.of()).companies();
		Map<String, Double> expected = WeeklyScreening.averagePercentiles(companies, inOrder(QUARTERS, MARGIN, REVENUE));
		assertFalse(expected.isEmpty());

		for (List<String> order : List.of(List.of(QUARTERS, REVENUE, MARGIN), List.of(MARGIN, QUARTERS, REVENUE),
				List.of(MARGIN, REVENUE, QUARTERS), List.of(REVENUE, QUARTERS, MARGIN), List.of(REVENUE, MARGIN, QUARTERS))) {
			assertEquals(expected, WeeklyScreening.averagePercentiles(companies, inOrder(order.toArray(String[]::new))),
					order.toString());
		}
	}

	/** Exact to the last digit in every JVM, so the ranking is too. */
	@Test
	void theImprovementScoreAddsItsStoredPartsByMetricName() {
		var ranked = WeeklyScreeningTest.select(WeeklyScreeningTest.randomUniverse(350, 1), List.of(), List.of())
				.rankings().get(Perspective.IMPROVEMENT);
		assertFalse(ranked.isEmpty());

		for (var company : ranked) {
			Map<String, Double> parts = company.components();
			assertEquals((parts.get(QUARTERS) + parts.get(MARGIN) + parts.get(REVENUE)) / 3, company.score(),
					company.companyId());
		}
	}

	private static Map<String, Boolean> inOrder(String... metrics) {
		Map<String, Boolean> out = new LinkedHashMap<>();
		for (String metric : metrics) {
			out.put(metric, true);
		}
		return out;
	}
}
