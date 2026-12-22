package com.buffetttest.evaluation.screening;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.buffetttest.evaluation.screening.WeeklyScreeningTest.company;
import static com.buffetttest.evaluation.screening.WeeklyScreeningTest.select;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import com.buffetttest.evaluation.screening.WeeklyScreening.PeerGroup;
import com.buffetttest.evaluation.screening.WeeklyScreening.Perspective;
import com.buffetttest.evaluation.screening.WeeklyScreening.Ranked;

/**
 * B10-02 3): the VALUE peer groups of small divisions, on one valuation model (GENERAL, PER). The rule is division →
 * whole KSIC section → whole model. The code compares only the companies left over at each step instead, so three of
 * these tests fail until B10-04 corrects it; the two with 8 in the division show the case that already works.
 */
class PeerGroupReproductionTest {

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

	private static Ranked ranked(List<Map<String, Object>> companies, String companyId) {
		return select(companies, List.of(), List.of()).rankings().get(Perspective.VALUE).stream()
				.filter(r -> r.companyId().equals(companyId)).findFirst().orElseThrow();
	}
}
