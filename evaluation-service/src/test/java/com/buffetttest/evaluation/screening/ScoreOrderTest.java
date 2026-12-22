package com.buffetttest.evaluation.screening;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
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
			assertEquals(Math.rint((parts.get(QUARTERS) + parts.get(MARGIN) + parts.get(REVENUE)) / 3 * 1e12) / 1e12, company.score(),
					company.companyId());
		}
	}

	/** 0.1 + 0.2 + 0.3 and 0.2 + 0.3 + 0.1 differ in the last digit; both companies have the same average rank. */
	@Test
	void companiesWithTheSameAverageAreTiedWhateverTheirPartsAddUpTo() {
		int[][] places = { { 2, 3, 1 }, { 1, 2, 3 }, { 0, 0, 0 }, { 3, 1, 2 }, { 4, 4, 4 }, { 5, 5, 5 }, { 6, 6, 6 },
				{ 7, 7, 7 }, { 8, 8, 8 }, { 9, 9, 9 }, { 10, 10, 10 } };
		List<Map<String, Object>> companies = new ArrayList<>();
		for (int i = 0; i < places.length; i++) {
			companies.add(WeeklyScreeningTest.company("C" + (char) ('A' + i), "21", "GENERAL",
					Map.of(QUARTERS, (double) places[i][0], MARGIN, (double) places[i][1], REVENUE, (double) places[i][2])));
		}
		var tied = WeeklyScreeningTest.select(companies, List.of(), List.of()).rankings().get(Perspective.IMPROVEMENT)
				.stream().filter(r -> List.of("CA", "CB", "CD").contains(r.companyId())).toList();

		assertEquals(List.of("CA", "CB", "CD"), tied.stream().map(WeeklyScreening.Ranked::companyId).toList());
		assertEquals(1, tied.stream().map(WeeklyScreening.Ranked::score).distinct().count());
	}

	private static Map<String, Boolean> inOrder(String... metrics) {
		Map<String, Boolean> out = new LinkedHashMap<>();
		for (String metric : metrics) {
			out.put(metric, true);
		}
		return out;
	}
}
