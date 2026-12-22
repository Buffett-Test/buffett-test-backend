package com.buffetttest.evaluation.screening;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.buffetttest.evaluation.screening.WeeklyScreeningTest.company;
import static com.buffetttest.evaluation.screening.WeeklyScreeningTest.randomUniverse;
import static com.buffetttest.evaluation.screening.WeeklyScreeningTest.select;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.screening.WeeklyScreening.Perspective;
import com.buffetttest.evaluation.screening.WeeklyScreening.Result;

/** B09-04: the stored screening record alone is enough to restore the selection. */
class ScreeningRecordTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test
	void screeningAgainFromTheStoredInputsGivesTheSameRecord() {
		Result result = select(universe(), failed(), previous());
		Map<String, Object> stored = stored(result);

		Result again = WeeklyScreening.select(inputOf(stored), previousInput(stored));

		assertEquals(result.companyIds(), again.companyIds());
		assertEquals(stored, stored(again));
	}

	/** Needs no metric to be scored again, so it also holds when the rules have changed since. */
	@Test
	void theStoredScoresAloneRestoreTheThirtyInOrder() {
		Result result = select(universe(), failed(), previous());

		assertEquals(30, result.companyIds().size());
		assertEquals(result.companyIds(), restoreFromScores(stored(result)));
	}

	/** Selected by the version before B09-04 (0859d98) from the same input. */
	@Test
	void recordingMoreDoesNotChangeTheSelection() {
		assertEquals(List.of("003", "001", "085", "069", "111", "079", "045", "087", "116", "061",
				"020", "058", "011", "113", "063", "082", "000", "119", "108", "029",
				"117", "103", "057", "002", "064", "026", "070", "042", "088", "024"),
				select(randomUniverse(120, 7), List.of(), List.of("003", "001")).companyIds());
	}

	@Test
	void everyCompanyKeepsItsInputsAndNullStaysNull() {
		Map<String, Object> noPer = new HashMap<>();
		noPer.put("PER", null);
		Map<String, Object> stored = stored(select(List.of(
				company("A", "21", "GENERAL", noPer),
				company("HALT", "26", "CYCLICAL", Map.of(), 5),
				company("NO-TYPE", null, null, Map.of(), null)), List.of(), List.of()));

		Map<String, Object> a = companyRow(stored, "A");
		assertEquals("A", a.get("name"));
		assertEquals("GENERAL", a.get("companyType"));
		assertEquals("21", a.get("industryDivision"));
		assertEquals(0, a.get("zeroVolumeDays5"));
		assertTrue(object(a.get("metrics")).containsKey("PER"));
		assertNull(object(a.get("metrics")).get("PER"));
		assertTrue(object(a.get("metrics")).keySet().containsAll(ScreeningInput.METRICS));
		assertEquals(false, perspective(a, Perspective.VALUE).get("eligible"));
		assertEquals(true, perspective(a, Perspective.QUALITY).get("eligible"));

		Map<String, Object> halted = companyRow(stored, "HALT");
		for (Perspective p : Perspective.values()) {
			assertEquals(Map.of("eligible", false), perspective(halted, p));
		}
		Map<String, Object> noType = companyRow(stored, "NO-TYPE");
		assertTrue(noType.containsKey("companyType"));
		assertNull(noType.get("companyType"));
		assertNull(noType.get("zeroVolumeDays5"));
	}

	@Test
	void everyRankedCompanyKeepsItsScorePartsAndPeerGroups() {
		List<Map<String, Object>> companies = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			companies.add(company("C" + i, "26", "GENERAL", Map.of("PER", 5.0 + i)));
		}
		companies.add(company("RETAIL", "47", "GENERAL", Map.of("PER", 30.0)));
		companies.add(company("BANK", "64", "BANK_INSURANCE", Map.of()));
		Map<String, Object> stored = stored(select(companies, List.of(), List.of()));

		Map<String, Object> value = perspective(companyRow(stored, "C0"), Perspective.VALUE);
		assertEquals(Map.of("model", Map.of("name", "PER", "size", 9), "industry", Map.of("name", "D26", "size", 8),
				"growth", Map.of("name", "REVENUE_GROWTH_YOY+IMPROVED_QUARTERS_4Q", "size", 9)), value.get("peerGroups"));
		assertEquals(Map.of("PER:model", 1.0, "PER:industry", 1.0, "cheapness", 1.0, "REVENUE_GROWTH_YOY", 0.5,
				"IMPROVED_QUARTERS_4Q", 0.5, "growth", 0.5), value.get("components"));
		assertEquals(0.75, value.get("score"));

		Map<String, Object> quality = perspective(companyRow(stored, "BANK"), Perspective.QUALITY);
		assertEquals(Map.of("path", Map.of("name", "ROE", "size", 1)), quality.get("peerGroups"));
		assertEquals(Map.of("level", 1.0, "stability", 1.0), quality.get("components"));
		assertEquals(java.util.Set.of("level", "stability", "health", "cash"), object(perspective(
				companyRow(stored, "C0"), Perspective.QUALITY).get("components")).keySet());

		Map<String, Object> improvement = perspective(companyRow(stored, "C0"), Perspective.IMPROVEMENT);
		assertEquals(Map.of("all", Map.of("name", "ALL", "size", 10)), improvement.get("peerGroups"));
		assertEquals(java.util.Set.of("OPERATING_MARGIN_CHANGE_YOY", "REVENUE_GROWTH_YOY", "IMPROVED_QUARTERS_4Q"),
				object(improvement.get("components")).keySet());
	}

	@Test
	void theRecordNamesTheRulesTheTieBreakAndTheCompaniesTheCapSkipped() {
		List<Map<String, Object>> companies = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			companies.add(company("D26-" + i, "26", "GENERAL", Map.of()));
		}
		companies.add(company("OTHER", "21", "GENERAL", Map.of()));
		Result result = select(companies, List.of(), List.of("GONE", "D26-4"));
		Map<String, Object> stored = stored(result);

		assertEquals(WeeklyScreening.RULE_VERSION, stored.get("ruleVersion"));
		assertEquals("COMPANY_ID_ASC", stored.get("tieBreak"));
		assertEquals(List.of("GONE", "D26-4"), object(stored.get("previousCandidates")).get("input"));
		// D26-4 came in as last week's candidate and D26-0..3 were taken in turn; nobody was over the cap of 3.
		assertEquals(Map.of(), object(object(stored.get("industryCapSkippedCompanies")).get("VALUE")));

		for (int i = 5; i < 20; i++) {
			companies.add(company("D26-%02d".formatted(i), "26", "GENERAL", Map.of()));
		}
		stored = stored(select(companies, List.of(), List.of()));
		for (Perspective p : Perspective.values()) {
			List<?> skipped = (List<?>) object(object(stored.get("industryCapSkippedCompanies")).get(p.name())).get("26");
			assertEquals(object(object(stored.get("industryCapSkips")).get(p.name())).get("26"), skipped.size());
			assertFalse(skipped.isEmpty());
		}
	}

	/** Scores and ranks are for administrators: the Small request carries the snapshot and nothing of the record. */
	@Test
	void theSmallRequestCarriesNothingOfTheRecord() {
		var batch = new EvaluationBatch("2026-W51", WeeklyScreeningTest.WINDOW.asOf(), List.of());
		Map<String, Object> snapshot = Map.of("companyId", "A", "snapshotId", "S", "asOf", "2026-12-19T09:00:00+09:00");

		Map<String, Object> request = batch.smallRequest("A", "E", "S", snapshot);

		assertEquals(java.util.Set.of("meta", "companyId", "evaluationId", "snapshotId", "snapshot", "conditions"),
				request.keySet());
		assertEquals(snapshot, request.get("snapshot"));
	}

	@Test
	void aRecordOfThreeHundredFiftyCompaniesStaysUnderOneMegabyte() {
		int bytes = JSON.writeValueAsString(select(randomUniverse(350, 1), List.of(), List.of()).record())
				.getBytes(StandardCharsets.UTF_8).length;
		System.out.println("Screening record of 350 companies: " + bytes + " bytes");
		assertTrue(bytes < 1_000_000, bytes + " bytes");
	}

	// ---------- restoring ----------

	/** The input of the week, from the record only. */
	static ScreeningInput inputOf(Map<String, Object> stored) {
		List<Map<String, Object>> companies = new ArrayList<>();
		for (Map<String, Object> row : rows(stored.get("companies"))) {
			Map<String, Object> company = new HashMap<>(row);
			List<Map<String, Object>> metrics = new ArrayList<>();
			object(row.get("metrics")).forEach((name, value) -> {
				Map<String, Object> metric = new HashMap<>();
				metric.put("name", name);
				metric.put("value", value);
				metrics.add(metric);
			});
			company.put("screeningMetrics", metrics);
			companies.add(company);
		}
		List<Map<String, Object>> failed = new ArrayList<>();
		object(stored.get("dataFailed")).forEach((id, reason) -> failed.add(Map.of("companyId", id, "reason", reason)));
		return ScreeningInput.from(Map.of("priceDate", stored.get("priceDate"), "asOf", stored.get("asOf"),
				"companies", companies, "failed", failed), WeeklyScreeningTest.WINDOW);
	}

	/** Written apart from {@link WeeklyScreening} on purpose: orders the stored scores and deals the places out. */
	static List<String> restoreFromScores(Map<String, Object> stored) {
		Map<Perspective, List<Map<String, Object>>> ranked = new LinkedHashMap<>();
		for (Perspective p : Perspective.values()) {
			ranked.put(p, new ArrayList<>(rows(stored.get("companies")).stream()
					.filter(row -> Boolean.TRUE.equals(perspective(row, p).get("eligible")))
					.sorted(Comparator.comparingDouble((Map<String, Object> row) ->
							((Number) perspective(row, p).get("score")).doubleValue()).reversed()
							.thenComparing(row -> (String) row.get("companyId"))).toList()));
			for (int i = 0; i < ranked.get(p).size(); i++) {
				assertEquals(i + 1, perspective(ranked.get(p).get(i), p).get("rank"));
			}
		}
		Map<String, Object> previous = object(stored.get("previousCandidates"));
		List<String> selected = new ArrayList<>(previousInput(stored).stream().distinct()
				.filter(id -> !object(previous.get("excluded")).containsKey(id)).toList());
		Map<String, Integer> used = new HashMap<>();
		int target = (int) stored.get("target");
		while (selected.size() < target && ranked.values().stream().anyMatch(rows -> !rows.isEmpty())) {
			for (Perspective p : Perspective.values()) {
				while (selected.size() < target && !ranked.get(p).isEmpty()) {
					Map<String, Object> next = ranked.get(p).removeFirst();
					String slot = p + "/" + next.get("industryDivision");
					if (!selected.contains((String) next.get("companyId")) && used.getOrDefault(slot, 0) < 3) {
						used.merge(slot, 1, Integer::sum);
						selected.add((String) next.get("companyId"));
						break;
					}
				}
			}
		}
		return selected;
	}

	/** As it comes back from the jsonb column. */
	static Map<String, Object> stored(Result result) {
		return JSON.readValue(JSON.writeValueAsString(result.record()), new TypeReference<Map<String, Object>>() {});
	}

	// ---------- fixtures ----------

	/** Ties, missing values, a trading halt and unknown types on top of the random companies. */
	static List<Map<String, Object>> universe() {
		List<Map<String, Object>> companies = randomUniverse(120, 7);
		Map<String, Object> noDebt = new HashMap<>();
		noDebt.put("DEBT_RATIO", null);
		noDebt.put("INTEREST_COVERAGE", null);
		companies.add(company("TIE-B", "26", "GENERAL", Map.of("PER", 4.0)));
		companies.add(company("TIE-A", "26", "GENERAL", Map.of("PER", 4.0)));
		companies.add(company("NO-DEBT", "28", "GENERAL", noDebt));
		companies.add(company("NO-TYPE", null, null, Map.of()));
		companies.add(company("HALT", "21", "GENERAL", Map.of(), 5));
		companies.add(company("PREV", "21", "GENERAL", Map.of()));
		return companies;
	}

	static List<Map<String, Object>> failed() {
		return List.of(Map.of("companyId", "FAILED", "name", "x", "reason", "수집 전"));
	}

	static List<String> previous() {
		return List.of("PREV", "FAILED", "HALT");
	}

	@SuppressWarnings("unchecked")
	static List<String> previousInput(Map<String, Object> stored) {
		return (List<String>) object(stored.get("previousCandidates")).get("input");
	}

	static Map<String, Object> companyRow(Map<String, Object> stored, String companyId) {
		return rows(stored.get("companies")).stream().filter(row -> companyId.equals(row.get("companyId")))
				.findFirst().orElseThrow();
	}

	static Map<String, Object> perspective(Map<String, Object> companyRow, Perspective p) {
		return object(object(companyRow.get("perspectives")).get(p.name()));
	}

	@SuppressWarnings("unchecked")
	static Map<String, Object> object(Object value) {
		return (Map<String, Object>) value;
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> rows(Object value) {
		return (List<Map<String, Object>>) value;
	}
}
