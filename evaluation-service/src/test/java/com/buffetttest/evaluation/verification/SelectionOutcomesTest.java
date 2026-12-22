package com.buffetttest.evaluation.verification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import com.buffetttest.evaluation.verification.SelectionOutcomes.Entry;
import com.buffetttest.evaluation.verification.SelectionOutcomes.Outcome;


class SelectionOutcomesTest {

	private static final List<Entry> ENTRIES = List.of(new Entry("A", "EV-A"), new Entry("B", "EV-B"), new Entry("C", null));

	@Test
	void splitsComparedAndNotComparedCompaniesIntoOneOutcomeEach() {
		var split = SelectionOutcomes.split(result("PARTIAL", "SELECTED",
				List.of(row("A", "EV-A", "verdict", "CANDIDATE")),
				List.of(row("B", null, "status", "FAILED"), row("C", null, "status", "NOT_EVALUATED"))), ENTRIES);

		assertNull(split.issue());
		assertEquals(List.of("PARTIAL", "SELECTED"), List.of(split.completion(), split.batchResult()));
		assertEquals(Map.of("A", new Outcome("CANDIDATE", "r"), "B", new Outcome("FAILED", "r"),
				"C", new Outcome("NOT_EVALUATED", "r")), split.outcomes());
	}

	@Test
	void keepsNoCompanyOutcomeWhenTheResultDoesNotCoverEachEntryOnceWithItsEvaluation() {
		Map<String, Object> a = row("A", "EV-A", "verdict", "CANDIDATE");
		Map<String, Object> b = row("B", "EV-B", "status", "REVIEW_REQUIRED");
		Map<String, Object> c = row("C", null, "status", "NOT_EVALUATED");
		Map<String, String> cases = Map.of(
				"missing", issue(List.of(a), List.of(b)),
				"duplicate", issue(List.of(a), List.of(b, c, row("A", "EV-A", "status", "FAILED"))),
				"unknown", issue(List.of(a), List.of(b, c, row("Z", null, "status", "FAILED"))),
				"other evaluation", issue(List.of(row("A", "EV-other", "verdict", "CANDIDATE")), List.of(b, c)),
				"compared without evaluation", issue(List.of(row("C", null, "verdict", "NOT_APPLICABLE")), List.of(a, b)),
				"verdict outside the contract", issue(List.of(row("A", "EV-A", "verdict", "MAYBE")), List.of(b, c)),
				"status outside the contract", issue(List.of(a), List.of(b, row("C", null, "status", "CANDIDATE"))));
		cases.forEach((name, issue) -> assertTrue(issue != null, name));

		var badBatch = SelectionOutcomes.split(result("DONE", "SELECTED", List.of(a), List.of(b, c)), ENTRIES);
		assertEquals("completion 또는 batchResult가 계약 값이 아님", badBatch.issue());
		assertNull(badBatch.completion());
		assertTrue(badBatch.outcomes().isEmpty());
	}

	private static String issue(List<Map<String, Object>> verdicts, List<Map<String, Object>> notCompared) {
		var split = SelectionOutcomes.split(result("FULL", "SELECTED", verdicts, notCompared), ENTRIES);
		assertTrue(split.outcomes().isEmpty());
		return split.issue();
	}

	private static Map<String, Object> result(String completion, String batchResult, List<Map<String, Object>> verdicts,
			List<Map<String, Object>> notCompared) {
		return Map.of("completion", completion, "batchResult", batchResult, "verdicts", verdicts, "notCompared", notCompared);
	}

	private static Map<String, Object> row(String companyId, String evaluationId, String field, String value) {
		Map<String, Object> row = new HashMap<>();
		row.put("companyId", companyId);
		row.put("evaluationId", evaluationId);
		row.put(field, value);
		row.put("reason", "r");
		return row;
	}
}
