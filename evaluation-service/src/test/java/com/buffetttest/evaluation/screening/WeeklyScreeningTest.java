package com.buffetttest.evaluation.screening;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.client.EvaluationClientsTest;
import com.buffetttest.evaluation.screening.WeeklyScreening.Perspective;
import com.buffetttest.evaluation.screening.WeeklyScreening.Ranked;
import com.buffetttest.evaluation.screening.WeeklyScreening.Result;
import com.buffetttest.evaluation.screening.WeeklyScreening.Selection;


/** B02-02 pre-screening: normal, tie, missing, duplicate and shortage cases. */
class WeeklyScreeningTest {

	static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));

	// ---------- normal ----------

	@Test
	void normalWeekSelectsThirtyDistinctCompaniesTenPerPerspective() {
		Result result = select(randomUniverse(120, 7), List.of(), List.of());

		assertEquals(30, result.selected().size());
		assertEquals(30, new HashSet<>(result.companyIds()).size());
		assertEquals(Map.of("VALUE", 10L, "QUALITY", 10L, "IMPROVEMENT", 10L), countBySource(result));
		assertEquals(0, result.shortfall());
		assertFalse(result.record().containsKey("shortfall"));
		for (Perspective p : Perspective.values()) {
			List<Integer> ranks = result.selected().stream().filter(s -> s.selectedBy().equals(p.name()))
					.map(Selection::rank).toList();
			assertEquals(ranks.stream().sorted().toList(), ranks, "picks follow the ranking of " + p);
		}
	}

	@Test
	void lastWeeksCandidatesComeFirstAndExcludedOnesKeepTheirReason() {
		List<Map<String, Object>> companies = randomUniverse(120, 11);
		companies.add(company("PREV-OK", "21", "GENERAL", Map.of()));
		companies.add(company("PREV-HALT", "21", "GENERAL", Map.of(), 5));
		List<Map<String, Object>> failed = List.of(Map.of("companyId", "PREV-FAILED", "name", "x", "reason", "수집 전"));

		Result result = select(companies, failed, List.of("PREV-OK", "PREV-FAILED", "PREV-HALT", "PREV-GONE"));

		assertEquals("PREV-OK", result.selected().getFirst().companyId());
		assertEquals("PREVIOUS_CANDIDATE", result.selected().getFirst().selectedBy());
		assertEquals(Map.of("PREV-FAILED", "DATA_FAILED: 수집 전", "PREV-HALT", "TRADING_HALT_SUSPECTED",
				"PREV-GONE", "NOT_IN_SCREENING_RESPONSE"), result.previousExcluded());
		assertEquals(30, result.selected().size());
		// 29 remaining slots: as even as possible across the three perspectives
		assertEquals(Map.of("PREVIOUS_CANDIDATE", 1L, "VALUE", 10L, "QUALITY", 10L, "IMPROVEMENT", 9L), countBySource(result));
	}

	@Test
	void everyPerspectiveTakesAtMostThreePerIndustry() {
		List<Map<String, Object>> companies = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			// one industry that leads all three perspectives
			companies.add(company("D26-" + i, "26", "GENERAL", Map.of("PER", 1.0 + i / 10.0, "ROIC_5Y_AVG", 0.5,
					"OPERATING_MARGIN_CHANGE_YOY", 0.3, "REVENUE_GROWTH_YOY", 0.5, "IMPROVED_QUARTERS_4Q", 4.0)));
		}
		for (String division : List.of("20", "21", "28", "47")) {
			for (int i = 0; i < 5; i++) {
				companies.add(company("D" + division + "-" + i, division, "GENERAL", Map.of("PER", 20.0 + i)));
			}
		}

		Result result = select(companies, List.of(), List.of());

		for (Perspective p : Perspective.values()) {
			long d26 = result.selected().stream()
					.filter(s -> s.selectedBy().equals(p.name()) && s.companyId().startsWith("D26-")).count();
			assertEquals(3, d26, p.name());
			assertTrue(result.industryCapSkips().get(p).get("26") > 0, p.name());
		}
		// 20 other companies + 3 per perspective from 26 = 29; the 10th D26 company stays out
		assertEquals(29, result.selected().size());
		assertEquals(1, result.cappedOut());
		assertTrue(result.shortfallReason().contains("1 more are eligible"), result.shortfallReason());
		assertTrue(result.record().get("industryCapSkips") instanceof Map<?, ?>);
	}

	@Test
	void smallIndustriesAreRankedInTheirKsicSectionOrTheWholePool() {
		List<Map<String, Object>> companies = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			companies.add(company("BIG-" + i, "26", "GENERAL", Map.of()));
		}
		for (int i = 0; i < 4; i++) {
			companies.add(company("C21-" + i, "21", "GENERAL", Map.of()));
			companies.add(company("C22-" + i, "22", "GENERAL", Map.of()));
		}
		companies.add(company("RETAIL", "47", "GENERAL", Map.of()));

		Map<String, String> groups = new HashMap<>();
		select(companies, List.of(), List.of()).rankings().get(Perspective.VALUE)
				.forEach(r -> groups.put(r.companyId(), r.industryGroup()));

		assertEquals("D26", groups.get("BIG-0"));
		assertEquals("SC", groups.get("C21-0"));
		assertEquals("SC", groups.get("C22-3"));
		assertEquals("ALL", groups.get("RETAIL"));
		assertEquals("K", WeeklyScreening.ksicSection("64"));
		assertEquals("F", WeeklyScreening.ksicSection("41"));
	}

	@Test
	void valueTrapGuardsAreStricterForCyclicalCompanies() {
		Result result = select(List.of(
				company("LOSS", "21", "GENERAL", Map.of("OPERATING_INCOME", -1.0)),
				company("DECLINE", "21", "GENERAL", Map.of("DECLINED_QUARTERS_4Q", 3.0)),
				company("DEBT", "21", "GENERAL", Map.of("DEBT_RATIO", 0.9, "DEBT_RATIO_CHANGE", 0.6)),
				company("DEBT-HIGH-BASE", "21", "GENERAL", Map.of("DEBT_RATIO", 3.55, "DEBT_RATIO_CHANGE", 0.55)),
				company("DEBT-FAST", "21", "GENERAL", Map.of("DEBT_RATIO", 1.25, "DEBT_RATIO_CHANGE", 0.45)),
				company("DEBT-SMALL-BASE", "21", "GENERAL", Map.of("DEBT_RATIO", 0.2, "DEBT_RATIO_CHANGE", 0.15)),
				company("CYC-DEBT", "20", "CYCLICAL", Map.of("DEBT_RATIO", 0.6, "DEBT_RATIO_CHANGE", 0.25)),
				company("GEN-DEBT", "21", "GENERAL", Map.of("DEBT_RATIO", 0.6, "DEBT_RATIO_CHANGE", 0.25)),
				company("CYC-DECLINE", "20", "CYCLICAL", Map.of("DECLINED_QUARTERS_4Q", 2.0)),
				company("GEN-DECLINE", "21", "GENERAL", Map.of("DECLINED_QUARTERS_4Q", 2.0)),
				company("BANK-DEBT", "64", "BANK_INSURANCE", Map.of("DEBT_RATIO_CHANGE", 3.0)),
				company("BROKER-DEBT", "66", "CAPITAL_MARKETS", Map.of("DEBT_RATIO_CHANGE", 3.0))), List.of(), List.of());

		Map<String, List<String>> value = result.perspectiveExclusions().get(Perspective.VALUE);
		assertEquals(List.of("GUARD:OPERATING_LOSS_TTM"), value.get("LOSS"));
		assertEquals(List.of("GUARD:OPERATING_INCOME_DECLINE"), value.get("DECLINE"));
		assertEquals(List.of("GUARD:DEBT_RATIO_SURGE"), value.get("DEBT"), "30% -> 90%");
		assertNull(value.get("DEBT-HIGH-BASE"), "300% -> 355% is +55%p but only 1.18x");
		assertEquals(List.of("GUARD:DEBT_RATIO_SURGE"), value.get("DEBT-FAST"), "80% -> 125%: +45%p and 1.56x");
		assertNull(value.get("DEBT-SMALL-BASE"), "5% -> 20% is 4x but only +15%p");
		assertEquals(List.of("GUARD:DEBT_RATIO_SURGE"), value.get("CYC-DEBT"), "cyclical: +20%p and 1.3x");
		assertNull(value.get("GEN-DEBT"), "35% -> 60% passes for a general company");
		assertEquals(List.of("GUARD:OPERATING_INCOME_DECLINE"), value.get("CYC-DECLINE"));
		assertNull(value.get("GEN-DECLINE"));
		assertNull(value.get("BANK-DEBT"), "debt ratio is not a guard for banks");
		assertNull(value.get("BROKER-DEBT"), "nor for capital-markets firms");
		// guarded companies can still enter through other perspectives
		assertTrue(ranked(result, Perspective.QUALITY).contains("LOSS"));
	}

	@Test
	void aLossMakerWithTwoProfitableQuartersStaysInImprovementAsATurnaround() {
		Result result = select(List.of(
				company("ONE-QUARTER", "21", "GENERAL", Map.of("OPERATING_INCOME", -1.0, "PROFITABLE_QUARTERS_4Q", 1.0)),
				company("TWO-QUARTERS", "21", "GENERAL", Map.of("OPERATING_INCOME", -1.0, "PROFITABLE_QUARTERS_4Q", 2.0)),
				company("PROFIT", "21", "GENERAL", Map.of("PROFITABLE_QUARTERS_4Q", 1.0))), List.of(), List.of());

		assertEquals(Map.of("ONE-QUARTER", List.of("GUARD:LOSS_WITHOUT_TURNAROUND")),
				result.perspectiveExclusions().get(Perspective.IMPROVEMENT));
		assertEquals(List.of("PROFIT", "TWO-QUARTERS"), ranked(result, Perspective.IMPROVEMENT).stream().sorted().toList());
		assertEquals(List.of("TURNAROUND"), flagsOf(result, Perspective.IMPROVEMENT, "TWO-QUARTERS"));
		assertEquals(List.of(), flagsOf(result, Perspective.IMPROVEMENT, "PROFIT"));
		// The last four quarters are still a loss, so it is not undervalued.
		assertEquals(List.of("GUARD:OPERATING_LOSS_TTM"),
				result.perspectiveExclusions().get(Perspective.VALUE).get("TWO-QUARTERS"));
	}

	@Test
	void growthCorrectionWeighsRevenueGrowthAndImprovedQuartersEqually() {
		Result result = select(List.of(
				company("X-REVENUE", "21", "GENERAL", Map.of("REVENUE_GROWTH_YOY", 0.4, "IMPROVED_QUARTERS_4Q", 1.0)),
				company("Y-EARNINGS", "21", "GENERAL", Map.of("REVENUE_GROWTH_YOY", 0.05, "IMPROVED_QUARTERS_4Q", 4.0))),
				List.of(), List.of());

		List<Ranked> value = result.rankings().get(Perspective.VALUE);
		assertEquals(value.getFirst().score(), value.getLast().score(), 1e-9,
				"a quarter of fast revenue does not outrank four quarters of earnings growth");
		assertEquals(List.of("IMPROVED_QUARTERS_4Q"), CompanyType.BANK_INSURANCE.growthMetrics());
		assertEquals(List.of("IMPROVED_QUARTERS_4Q"), CompanyType.CAPITAL_MARKETS.growthMetrics());

		Map<String, Object> noImproved = new HashMap<>();
		noImproved.put("IMPROVED_QUARTERS_4Q", null);
		Result missing = select(List.of(company("NO-IMPROVED", "21", "GENERAL", noImproved)), List.of(), List.of());
		assertTrue(missing.perspectiveExclusions().get(Perspective.VALUE).get("NO-IMPROVED")
				.contains("MISSING:IMPROVED_QUARTERS_4Q"));
	}

	@Test
	void oneOffIncomeIsNotFlaggedForHoldingCompanies() {
		Result result = select(List.of(
				company("GEN", "21", "GENERAL", Map.of("NET_INCOME_TO_OPERATING_INCOME", 2.5)),
				company("HOLD", "64", "HOLDING", Map.of("NET_INCOME_TO_OPERATING_INCOME", 2.5))), List.of(), List.of());

		assertTrue(flagsOf(result, Perspective.QUALITY, "GEN").contains("ONE_OFF_INCOME_SUSPECTED"));
		assertFalse(flagsOf(result, Perspective.QUALITY, "HOLD").contains("ONE_OFF_INCOME_SUSPECTED"));
	}

	@Test
	void aCyclicalCompanyIsValuedOnFiveYearNormalizedPerAndPbrNotOnPer() {
		Map<String, Object> noNormalized = new HashMap<>();
		noNormalized.put("PER_NORMALIZED_5Y", null);
		Map<String, Object> noPer = new HashMap<>();
		noPer.put("PER", null);
		Result result = select(List.of(
				company("CYC-NO-NORMALIZED", "20", "CYCLICAL", noNormalized),
				company("CYC-NO-PER", "20", "CYCLICAL", noPer)), List.of(), List.of());

		assertEquals(List.of("MISSING:PER_NORMALIZED_5Y"),
				result.perspectiveExclusions().get(Perspective.VALUE).get("CYC-NO-NORMALIZED"));
		assertEquals(List.of("CYC-NO-PER"), ranked(result, Perspective.VALUE));
	}

	@Test
	void bothFinancialTypesAndHoldingsAreValuedByPbrAndScoredOnTheRoePath() {
		Map<String, Object> noPer = new HashMap<>();
		noPer.put("PER", null);
		Result result = select(List.of(
				company("BANK", "64", "BANK_INSURANCE", noPer),
				company("BROKER", "66", "CAPITAL_MARKETS", noPer),
				company("HOLD", "64", "HOLDING", noPer)), List.of(), List.of());

		assertEquals(List.of("BANK", "BROKER", "HOLD"), ranked(result, Perspective.VALUE).stream().sorted().toList());
		for (String id : List.of("BANK", "BROKER", "HOLD")) {
			assertEquals(List.of("ROE_PATH"), flagsOf(result, Perspective.QUALITY, id));
		}
		assertEquals(List.of("PBR"), CompanyType.CAPITAL_MARKETS.valuationMetrics());
	}

	@Test
	void healthWeighsLowerDebtRatioAndHigherInterestCoverage() {
		Result result = select(List.of(
				company("LOW-DEBT", "21", "GENERAL", Map.of("DEBT_RATIO", 0.3)),
				company("HIGH-DEBT", "21", "GENERAL", Map.of("DEBT_RATIO", 2.0))), List.of(), List.of());

		assertEquals(List.of("LOW-DEBT", "HIGH-DEBT"), ranked(result, Perspective.QUALITY));
	}

	// ---------- tie ----------

	@Test
	void equalScoresAreOrderedByCompanyIdAscending() {
		Result result = select(List.of(
				company("B", "21", "GENERAL", Map.of()),
				company("C", "21", "GENERAL", Map.of()),
				company("A", "21", "GENERAL", Map.of())), List.of(), List.of());

		for (Perspective p : Perspective.values()) {
			assertEquals(List.of("A", "B", "C"), ranked(result, p));
			assertEquals(result.rankings().get(p).getFirst().score(), result.rankings().get(p).getLast().score());
		}
		assertEquals(List.of("A", "B", "C"), result.companyIds());
	}

	@Test
	void percentileGivesTheBestValueOneAndSharesTiedRanks() {
		var input = input(List.of(
				company("A", "21", "GENERAL", Map.of("PER", 5.0)),
				company("B", "21", "GENERAL", Map.of("PER", 10.0)),
				company("C", "21", "GENERAL", Map.of("PER", 10.0)),
				company("D", "21", "GENERAL", Map.of("PER", 20.0))), List.of());

		Map<String, Double> pct = WeeklyScreening.percentiles(input.companies(), "PER", false);

		assertEquals(1.0, pct.get("A"), 1e-9);
		assertEquals(0.5, pct.get("B"), 1e-9);
		assertEquals(0.5, pct.get("C"), 1e-9);
		assertEquals(0.0, pct.get("D"), 1e-9);
	}

	// ---------- missing ----------

	@Test
	void missingMetricLeavesOnlyThatPerspectiveAndIsNeverFilled() {
		Map<String, Object> noPer = new HashMap<>();
		noPer.put("PER", null);
		Map<String, Object> noHealth = new HashMap<>();
		noHealth.put("DEBT_RATIO", null);
		noHealth.put("INTEREST_COVERAGE", null);
		Result result = select(List.of(
				company("NO-PER", "21", "GENERAL", noPer),
				company("NO-HEALTH", "21", "GENERAL", noHealth),
				company("NO-TYPE", null, null, Map.of())), List.of(), List.of());

		assertEquals(List.of("MISSING:PER"), result.perspectiveExclusions().get(Perspective.VALUE).get("NO-PER"));
		assertTrue(ranked(result, Perspective.QUALITY).contains("NO-PER"));
		assertTrue(ranked(result, Perspective.IMPROVEMENT).contains("NO-PER"));

		Ranked health = result.rankings().get(Perspective.QUALITY).stream()
				.filter(r -> r.companyId().equals("NO-HEALTH")).findFirst().orElseThrow();
		assertTrue(health.flags().contains("NO_HEALTH_METRIC"));

		assertEquals(List.of("MISSING:industry"), result.perspectiveExclusions().get(Perspective.VALUE).get("NO-TYPE"));
		assertEquals(List.of("MISSING:companyType"), result.perspectiveExclusions().get(Perspective.QUALITY).get("NO-TYPE"));
		assertTrue(ranked(result, Perspective.IMPROVEMENT).contains("NO-TYPE"));
		assertEquals(3, result.selected().size());
	}

	@Test
	void commonExclusionsAndUncheckableInputsRemoveTheCompanyFromAllPerspectives() {
		Map<String, Object> noEquity = new HashMap<>();
		noEquity.put("TOTAL_EQUITY", null);
		Result result = select(List.of(
				company("HALT", "21", "GENERAL", Map.of(), 5),
				company("NO-VOLUME", "21", "GENERAL", Map.of(), null),
				company("YOUNG", "21", "GENERAL", Map.of("ANNUAL_YEARS", 2.0)),
				company("NO-ANNUAL", "21", "GENERAL", Map.of("ANNUAL_YEARS", 0.0)),
				company("IMPAIRED", "21", "GENERAL", Map.of("TOTAL_EQUITY", -1.0)),
				company("NO-EQUITY", "21", "GENERAL", noEquity),
				company("OK", "21", "GENERAL", Map.of(), 4)), List.of(), List.of());

		assertEquals(Map.of("HALT", List.of("TRADING_HALT_SUSPECTED"), "NO-VOLUME", List.of("TRADING_HALT_UNKNOWN"),
				"YOUNG", List.of("INSUFFICIENT_ANNUAL_DATA"), "NO-ANNUAL", List.of("INSUFFICIENT_ANNUAL_DATA"), "IMPAIRED", List.of("FULL_CAPITAL_IMPAIRMENT"),
				"NO-EQUITY", List.of("TOTAL_EQUITY_UNKNOWN")), result.commonExclusions());
		assertEquals(List.of("OK"), result.companyIds());
	}

	@Test
	void realDataServiceSampleKeepsNullsAndRecordsFailures() throws IOException {
		var body = JsonMapper.builder().build().readValue(EvaluationClientsTest.fixture("screening-metrics-response.json"),
				new TypeReference<Map<String, Object>>() {});
		var window = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-06"));
		ScreeningInput input = ScreeningInput.from(body, window);

		assertEquals(LocalDate.parse("2026-12-03"), input.priceDate());
		assertNull(input.companies().getFirst().metric("PER"), "masked KRX value stays null");
		Result result = WeeklyScreening.select(input, List.of());

		// PER/PBR are masked in the public sample, so nobody can be ranked as undervalued
		assertTrue(result.rankings().get(Perspective.VALUE).isEmpty());
		assertEquals(List.of("ROE_PATH"), flagsOf(result, Perspective.QUALITY, "105560"));
		assertTrue(result.perspectiveExclusions().get(Perspective.IMPROVEMENT).get("105560").contains("MISSING:REVENUE_GROWTH_YOY"));
		assertTrue(result.perspectiveExclusions().get(Perspective.QUALITY).get("028300").contains("GUARD:CFO_NEGATIVE_TWO_YEARS"));
		assertEquals(List.of("GUARD:LOSS_WITHOUT_TURNAROUND"), result.perspectiveExclusions().get(Perspective.IMPROVEMENT).get("028300"));
		assertEquals(List.of("000660", "105560"), result.companyIds().stream().sorted().toList());
		Map<String, Object> record = result.record();
		assertEquals(Map.of("count", 28, "reason", "Only 2 companies passed the common exclusions and at least one perspective"),
				record.get("shortfall"));
		assertEquals(2, ((Map<?, ?>) record.get("dataFailed")).size());
	}

	// ---------- duplicate ----------

	@Test
	void aCompanyLeadingSeveralPerspectivesIsSelectedOnceAndTheNextRankFillsTheSlot() {
		List<Map<String, Object>> companies = randomUniverse(120, 3);
		Map<String, Object> best = new HashMap<>(Map.of("PER", 0.5, "REVENUE_GROWTH_YOY", 9.0,
				"ROIC_5Y_AVG", 9.0, "OPERATING_MARGIN_5Y_AVG", 9.0, "OPERATING_MARGIN_CHANGE_YOY", 9.0,
				"IMPROVED_QUARTERS_4Q", 4.0, "OPERATING_MARGIN_RANGE_5Y", 0.0, "CFO_TO_NET_INCOME_5Y", 9.0,
				"FCF_POSITIVE_YEARS_5Y", 5.0, "DEBT_RATIO", 0.1));
		best.put("INTEREST_COVERAGE", 100.0);
		companies.add(company("STAR", "21", "GENERAL", best));

		Result result = select(companies, List.of(), List.of("STAR", "STAR"));

		assertEquals(1, result.companyIds().stream().filter("STAR"::equals).count());
		assertEquals(30, result.selected().size());
		Selection star = result.selected().getFirst();
		assertEquals(Map.of(Perspective.VALUE, 1, Perspective.QUALITY, 1, Perspective.IMPROVEMENT, 1), star.ranks());
		// STAR came in as last week's candidate, so VALUE (first in turn) starts from its second place and every
		// other pick is the best-ranked company not taken before it
		assertEquals(2, result.selected().stream().filter(s -> s.selectedBy().equals("VALUE")).findFirst().orElseThrow().rank());
		List<String> taken = new ArrayList<>();
		Map<String, Integer> used = new HashMap<>();
		for (Selection pick : result.selected()) {
			if (!pick.selectedBy().equals("PREVIOUS_CANDIDATE")) {
				Perspective p = Perspective.valueOf(pick.selectedBy());
				for (Ranked better : result.rankings().get(p).subList(0, pick.rank() - 1)) {
					assertTrue(taken.contains(better.companyId())
							|| used.getOrDefault(p + better.industry(), 0) >= WeeklyScreening.PER_INDUSTRY,
							pick.companyId() + " skipped " + better.companyId() + " without reason");
				}
				used.merge(p + result.rankings().get(p).get(pick.rank() - 1).industry(), 1, Integer::sum);
			}
			taken.add(pick.companyId());
		}
	}

	@Test
	void duplicateCompaniesInTheResponseAreAContractViolation() {
		var twice = List.of(company("A", "21", "GENERAL", Map.of()), company("A", "21", "GENERAL", Map.of()));
		assertThrows(IllegalStateException.class, () -> input(twice, List.of()));

		var alsoFailed = List.of(Map.<String, Object>of("companyId", "A", "name", "x", "reason", "r"));
		assertThrows(IllegalStateException.class,
				() -> input(List.of(company("A", "21", "GENERAL", Map.of())), alsoFailed));
	}

	@Test
	void unlistedMetricOrUnknownTypeIsAContractViolationNotAMissingValue() {
		Map<String, Object> c = company("A", "21", "GENERAL", Map.of());
		List<?> metrics = ((List<?>) c.get("screeningMetrics")).stream()
				.filter(m -> !"PER".equals(((Map<?, ?>) m).get("name"))).toList();
		c.put("screeningMetrics", metrics);
		assertThrows(IllegalStateException.class, () -> input(List.of(c), List.of()));

		Map<String, Object> odd = company("B", "21", "BANK", Map.of());
		assertThrows(IllegalStateException.class, () -> input(List.of(odd), List.of()));
		Map<String, Object> retired = company("C", "64", "FINANCIAL", Map.of());
		assertThrows(IllegalStateException.class, () -> input(List.of(retired), List.of()));
	}

	@Test
	void netDebtToEbitdaIsNeitherRequiredNorRead() {
		Map<String, Object> withIt = company("A", "21", "GENERAL", Map.of("NET_DEBT_TO_EBITDA", 9.0));
		Map<String, Object> without = company("B", "21", "GENERAL", Map.of());
		assertEquals(2, input(List.of(withIt, without), List.of()).companies().size());

		Result result = select(List.of(withIt, without), List.of(), List.of());
		Map<String, Double> quality = result.rankings().get(Perspective.QUALITY).stream()
				.collect(java.util.stream.Collectors.toMap(Ranked::companyId, Ranked::score));
		assertEquals(quality.get("A"), quality.get("B"), 1e-9);
	}

	@Test
	void responseForAnotherCutoffOrALaterTradingDayIsRejected() {
		Map<String, Object> body = body(List.of(company("A", "21", "GENERAL", Map.of())), List.of());
		body.put("asOf", "2026-12-12T09:00:00+09:00");
		assertThrows(IllegalStateException.class, () -> ScreeningInput.from(body, WINDOW));
		body.put("asOf", "2026-12-19T00:00:00Z");
		body.put("priceDate", "2026-12-19");
		assertThrows(IllegalStateException.class, () -> ScreeningInput.from(body, WINDOW));
	}

	// ---------- shortage ----------

	@Test
	void fewerEligibleCompaniesThanThirtySelectsAllAndRecordsTheShortfall() {
		List<Map<String, Object>> companies = new ArrayList<>();
		for (int i = 0; i < 7; i++) {
			companies.add(company("OK-" + i, "21", "GENERAL", Map.of("PER", 5.0 + i)));
		}
		for (int i = 0; i < 5; i++) {
			companies.add(company("HALT-" + i, "21", "GENERAL", Map.of(), 5));
		}

		Result result = select(companies, List.of(), List.of());

		assertEquals(7, result.selected().size());
		assertEquals(23, result.shortfall());
		assertEquals(Map.of("count", 23, "reason", "Only 7 companies passed the common exclusions and at least one perspective"),
				result.record().get("shortfall"));
		assertEquals(5, ((Map<?, ?>) result.record().get("commonExclusions")).size());
	}

	@Test
	void noEligibleCompanySelectsNothing() {
		Result result = select(List.of(company("HALT", "21", "GENERAL", Map.of(), 5)),
				List.of(Map.of("companyId", "F", "name", "x", "reason", "수집 전")), List.of());

		assertTrue(result.selected().isEmpty());
		assertEquals(30, result.shortfall());
	}

	// ---------- fixtures ----------

	static Result select(List<Map<String, Object>> companies, List<Map<String, Object>> failed, List<String> previous) {
		return WeeklyScreening.select(input(companies, failed), previous);
	}

	static ScreeningInput input(List<Map<String, Object>> companies, List<Map<String, Object>> failed) {
		return ScreeningInput.from(body(companies, failed), WINDOW);
	}

	static Map<String, Object> body(List<Map<String, Object>> companies, List<Map<String, Object>> failed) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("priceDate", "2026-12-18");
		body.put("asOf", "2026-12-19T09:00:00+09:00");
		body.put("companies", companies);
		body.put("failed", failed);
		return body;
	}

	static Map<String, Object> company(String id, String division, String type, Map<String, Object> overrides) {
		return company(id, division, type, overrides, 0);
	}

	static Map<String, Object> company(String id, String division, String type, Map<String, Object> overrides,
			Integer zeroVolumeDays) {
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("PER", 10.0);
		values.put("PBR", 1.0);
		values.put("ROE", 0.1);
		values.put("OPERATING_INCOME", 1.0e10);
		values.put("NET_INCOME_TO_OPERATING_INCOME", 0.8);
		values.put("TOTAL_EQUITY", 1.0e11);
		values.put("DEBT_RATIO", 1.0);
		values.put("DEBT_RATIO_CHANGE", 0.0);
		values.put("INTEREST_COVERAGE", 10.0);
		values.put("ANNUAL_YEARS", 5.0);
		values.put("PER_NORMALIZED_5Y", 10.0);
		values.put("ROIC_5Y_AVG", 0.1);
		values.put("OPERATING_MARGIN_5Y_AVG", 0.1);
		values.put("OPERATING_MARGIN_RANGE_5Y", 0.05);
		values.put("OPERATING_MARGIN_PERCENTILE_5Y", 0.5);
		values.put("ROE_5Y_AVG", 0.1);
		values.put("ROE_RANGE_5Y", 0.05);
		values.put("OPERATING_PROFIT_YEARS_5Y", 5.0);
		values.put("NET_INCOME_POSITIVE_YEARS_5Y", 5.0);
		values.put("FCF_POSITIVE_YEARS_5Y", 4.0);
		values.put("CFO_TO_NET_INCOME_5Y", 1.2);
		values.put("CFO_NEGATIVE_LAST2", 0.0);
		values.put("OPERATING_MARGIN_CHANGE_YOY", 0.01);
		values.put("REVENUE_GROWTH_YOY", 0.05);
		values.put("IMPROVED_QUARTERS_4Q", 2.0);
		values.put("DECLINED_QUARTERS_4Q", 1.0);
		values.put("PROFITABLE_QUARTERS_4Q", 4.0);
		values.putAll(overrides);
		List<Map<String, Object>> metrics = new ArrayList<>();
		values.forEach((name, value) -> {
			Map<String, Object> metric = new HashMap<>();
			metric.put("name", name);
			metric.put("value", value);
			if (value == null) {
				metric.put("reason", "fixture null");
			}
			metrics.add(metric);
		});
		Map<String, Object> company = new HashMap<>();
		company.put("companyId", id);
		company.put("name", id);
		company.put("market", "KOSPI");
		company.put("industryCode", division);
		company.put("industryDivision", division);
		company.put("companyType", type);
		company.put("marketCap", 1.0e12);
		company.put("zeroVolumeDays5", zeroVolumeDays);
		company.put("screeningMetrics", metrics);
		company.put("issues", List.of());
		return company;
	}

	/** Deterministic universe over several industries and the general, cyclical, bank-insurance and holding types. */
	static List<Map<String, Object>> randomUniverse(int size, long seed) {
		Random random = new Random(seed);
		String[][] kinds = { { "21", "GENERAL" }, { "26", "GENERAL" }, { "28", "GENERAL" }, { "47", "GENERAL" },
				{ "20", "CYCLICAL" }, { "64", "BANK_INSURANCE" }, { "64", "HOLDING" }, { "58", "GENERAL" } };
		List<Map<String, Object>> companies = new ArrayList<>();
		for (int i = 0; i < size; i++) {
			String[] kind = kinds[i % kinds.length];
			Map<String, Object> m = new HashMap<>();
			m.put("PER", 3 + random.nextDouble() * 30);
			m.put("PBR", 0.3 + random.nextDouble() * 3);
			m.put("PER_NORMALIZED_5Y", 3 + random.nextDouble() * 30);
			m.put("ROIC_5Y_AVG", random.nextDouble() * 0.3);
			m.put("OPERATING_MARGIN_5Y_AVG", random.nextDouble() * 0.3);
			m.put("OPERATING_MARGIN_RANGE_5Y", random.nextDouble() * 0.2);
			m.put("ROE_5Y_AVG", random.nextDouble() * 0.2);
			m.put("ROE_RANGE_5Y", random.nextDouble() * 0.1);
			m.put("CFO_TO_NET_INCOME_5Y", random.nextDouble() * 2);
			m.put("OPERATING_MARGIN_CHANGE_YOY", random.nextDouble() * 0.2 - 0.1);
			m.put("REVENUE_GROWTH_YOY", random.nextDouble() * 0.6 - 0.2);
			m.put("IMPROVED_QUARTERS_4Q", (double) random.nextInt(5));
			companies.add(company("%03d".formatted(i), kind[0], kind[1], m));
		}
		return companies;
	}

	private static Map<String, Long> countBySource(Result result) {
		return result.selected().stream().collect(Collectors.groupingBy(Selection::selectedBy, Collectors.counting()));
	}

	private static List<String> ranked(Result result, Perspective p) {
		return result.rankings().get(p).stream().map(Ranked::companyId).toList();
	}

	private static List<String> flagsOf(Result result, Perspective p, String companyId) {
		return result.rankings().get(p).stream().filter(r -> r.companyId().equals(companyId)).findFirst()
				.orElseThrow().flags();
	}
}
