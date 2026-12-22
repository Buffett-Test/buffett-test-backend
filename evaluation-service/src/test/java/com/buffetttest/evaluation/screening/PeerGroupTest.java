package com.buffetttest.evaluation.screening;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.buffetttest.evaluation.screening.WeeklyScreeningTest.company;
import static com.buffetttest.evaluation.screening.WeeklyScreeningTest.select;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import com.buffetttest.evaluation.screening.WeeklyScreening.PeerGroup;
import com.buffetttest.evaluation.screening.WeeklyScreening.Perspective;
import com.buffetttest.evaluation.screening.WeeklyScreening.Ranked;

/**
 * B10-02 3), B10-04 step 1: the VALUE peer group is the division, or with fewer than 8 in it the whole KSIC section, or
 * with fewer than 8 there the whole valuation model, never just the companies left over at that step.
 */
class PeerGroupTest {

	/** 26 and 21 are both in section C; 47 is section G. */
	private static final String BIG = "26";
	private static final String SMALL = "21";
	private static final String RETAIL = "47";

	@Test
	void aDivisionOfEightIsComparedWithinItself() {
		assertEquals(new PeerGroup("D21", 8), industryGroup(universe(8), SMALL + "-0"));
	}

	@Test
	void aDivisionOfSevenIsComparedWithItsWholeSection() {
		// 7 in division 21 + 10 in division 26 = the 17 companies of section C
		assertEquals(new PeerGroup("SC", 17), industryGroup(universe(7), SMALL + "-0"));
	}

	@Test
	void theDearestCompanyOfADivisionOfEightGetsNoCredit() {
		assertEquals(0.0, inIndustry(universe(8), SMALL + "-7"));
	}

	@Test
	void theCheapestOfSevenDearCompaniesIsNotTheBestOfItsIndustry() {
		// Every company of division 26 is cheaper, so 21-0 is the 11th of the 17 in section C, not the first.
		double percentile = inIndustry(universe(7), SMALL + "-0");
		assertTrue(percentile < 0.5, "percentile in the industry group: " + percentile);
	}

	@Test
	void theOnlyCompanyLeftOverIsComparedWithTheWholeModelAndGetsNoFullScore() {
		List<Map<String, Object>> companies = universe(8);
		companies.add(company(RETAIL, RETAIL, "GENERAL", Map.of("PER", 100.0)));

		// The dearest of all 19 companies: last in the model, so last in the group that falls back to the model.
		assertEquals(0.0, ranked(companies, RETAIL).components().get("PER:model"));
		assertEquals(0.0, inIndustry(companies, RETAIL));
	}

	@Test
	void theCompaniesOfALargeDivisionKeepTheirOwnGroup() {
		// They count as peers of the small division in their section, but are still compared within division 26.
		assertEquals(new PeerGroup("D26", 10), industryGroup(universe(7), BIG + "-0"));
		assertEquals(0.0, inIndustry(universe(7), BIG + "-9"));
	}

	@Test
	void financialAndHoldingCompaniesAreComparedOnPbrAcrossTheirWholeSection() {
		List<Map<String, Object>> companies = universe(8);
		for (int i = 0; i < 8; i++) {
			companies.add(company("BANK-" + i, "64", i < 4 ? "BANK_INSURANCE" : "HOLDING", Map.of("PBR", 0.3 + i / 10.0)));
		}
		companies.add(company("INSURER", "65", "BANK_INSURANCE", Map.of("PBR", 2.0)));
		companies.add(company("BROKER", "66", "CAPITAL_MARKETS", Map.of("PBR", 3.0)));
		companies.add(company("HOLD-C", "20", "HOLDING", Map.of("PBR", 4.0)));

		assertEquals(new PeerGroup("D64", 8), industryGroup(companies, "BANK-0"));
		assertEquals(new PeerGroup("SK", 10), industryGroup(companies, "INSURER"));
		assertEquals(0.0, ranked(companies, "BROKER").components().get("PBR:industry"));
		// The only holding company of section C: compared with the 11 PBR companies, not with the PER ones of section C.
		assertEquals(new PeerGroup("ALL", 11), industryGroup(companies, "HOLD-C"));
		assertEquals(0.0, ranked(companies, "HOLD-C").components().get("PBR:industry"));
	}

	@Test
	void aCyclicalCompanyIsComparedOnBothMultiplesInTheSameGroup() {
		List<Map<String, Object>> companies = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			companies.add(company("CHEM-" + i, "20", "CYCLICAL", Map.of("PER_NORMALIZED_5Y", 5.0 + i, "PBR", 0.5 + i / 10.0)));
		}
		companies.add(company("SHIP", "50", "CYCLICAL", Map.of("PER_NORMALIZED_5Y", 50.0, "PBR", 0.1)));

		assertEquals(new PeerGroup("ALL", 9), industryGroup(companies, "SHIP"));
		assertEquals(0.0, ranked(companies, "SHIP").components().get("PER_NORMALIZED_5Y:industry"));
		assertEquals(1.0, ranked(companies, "SHIP").components().get("PBR:industry"));
	}

	@Test
	void companiesWithoutTheMultipleOrBehindAGuardAreNoPeersAndGetNoScore() {
		Map<String, Object> noPer = new HashMap<>();
		noPer.put("PER", null);
		List<Map<String, Object>> companies = universe(7);
		companies.add(company("NO-PER", SMALL, "GENERAL", noPer));
		companies.add(company("LOSS", SMALL, "GENERAL", Map.of("OPERATING_INCOME", -1.0)));

		// Still 7 comparable companies in division 21, so the section is used, without the two.
		assertEquals(new PeerGroup("SC", 17), industryGroup(companies, SMALL + "-0"));
		assertFalse(rankedIds(companies, Perspective.VALUE).contains("NO-PER"));
		assertFalse(rankedIds(companies, Perspective.VALUE).contains("LOSS"));
	}

	@Test
	void aCompanyRecoveringFromLossesIsComparedLikeAnyOther() {
		List<Map<String, Object>> companies = universe(6);
		// Losses in past years, profitable over the last four quarters.
		companies.add(company("RECOVERED", SMALL, "GENERAL", Map.of("PER", 6.5, "OPERATING_PROFIT_YEARS_5Y", 2.0,
				"NET_INCOME_POSITIVE_YEARS_5Y", 2.0, "OPERATING_MARGIN_5Y_AVG", -0.02, "IMPROVED_QUARTERS_4Q", 4.0)));

		assertEquals(new PeerGroup("SC", 17), industryGroup(companies, "RECOVERED"));
		assertEquals(1 - 2 / 16.0, inIndustry(companies, "RECOVERED"), 1e-9, "third cheapest of the 17");
		assertTrue(rankedIds(companies, Perspective.IMPROVEMENT).contains("RECOVERED"));
	}

	/** Ten cheap companies in division 26 (PER 5–14) and the given number of dear ones in division 21 (PER 30 and up). */
	private static List<Map<String, Object>> universe(int small) {
		List<Map<String, Object>> companies = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			companies.add(company(BIG + "-" + i, BIG, "GENERAL", Map.of("PER", 5.0 + i)));
		}
		for (int i = 0; i < small; i++) {
			companies.add(company(SMALL + "-" + i, SMALL, "GENERAL", Map.of("PER", 30.0 + i)));
		}
		return companies;
	}

	private static PeerGroup industryGroup(List<Map<String, Object>> companies, String companyId) {
		return ranked(companies, companyId).peerGroups().get("industry");
	}

	private static double inIndustry(List<Map<String, Object>> companies, String companyId) {
		return ranked(companies, companyId).components().get("PER:industry");
	}

	private static List<String> rankedIds(List<Map<String, Object>> companies, Perspective p) {
		return select(companies, List.of(), List.of()).rankings().get(p).stream().map(Ranked::companyId).toList();
	}

	private static Ranked ranked(List<Map<String, Object>> companies, String companyId) {
		return select(companies, List.of(), List.of()).rankings().get(Perspective.VALUE).stream()
				.filter(r -> r.companyId().equals(companyId)).findFirst().orElseThrow();
	}
}
