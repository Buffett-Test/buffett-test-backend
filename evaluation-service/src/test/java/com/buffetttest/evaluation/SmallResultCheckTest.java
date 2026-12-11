package com.buffetttest.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import com.buffetttest.evaluation.EvaluationBatch.Condition;

/** Real Samsung Electronics snapshot from architecture examples (origin/main 3017ee5). */
class SmallResultCheckTest {

	static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-06"));
	static final EvaluationBatch BATCH = new EvaluationBatch("2026-W49", WINDOW.asOf(), List.of());
	static final String SNAPSHOT_ID = "SN-dec8bf785b3f824c";
	private static final String ROW = "/sections/coreFinancials/rows/0";

	private final Map<String, Object> snapshot = snapshot("005930");

	@Test
	void acceptsAResultWhoseEvidenceLinksToTheMappedSourceAndField() {
		assertNull(SmallResultCheck.reviewReason(BATCH, "005930", "EV-1", SNAPSHOT_ID, snapshot,
				result("005930", "EV-1", SNAPSHOT_ID, ref("S1", ROW + "/borrowings"), ref("S1", ROW + "/totalEquity"))));
	}

	@Test
	void flagsAResultForADifferentSnapshot() {
		String reason = SmallResultCheck.reviewReason(BATCH, "005930", "EV-1", SNAPSHOT_ID, snapshot,
				result("005930", "EV-1", "SN-other", ref("S1", ROW + "/borrowings")));
		assertEquals("Small 응답의 스냅샷 ID가 배치에 고정된 스냅샷과 다름", reason);
	}

	@Test
	void flagsAnotherAttemptOrBatchMeta() {
		assertTrue(SmallResultCheck.reviewReason(BATCH, "005930", "EV-1", SNAPSHOT_ID, snapshot,
				result("005930", "EV-old", SNAPSHOT_ID)).contains("평가 ID"));
		var otherBatch = new EvaluationBatch("2026-W50", WINDOW.asOf(), List.of());
		assertTrue(SmallResultCheck.reviewReason(otherBatch, "005930", "EV-1", SNAPSHOT_ID, snapshot,
				result("005930", "EV-1", SNAPSHOT_ID)).contains("meta"));
	}

	@Test
	void flagsEvidenceThatDoesNotLinkToTheSnapshot() {
		// S7 exists but is not the source mapped to the financial row.
		assertEquals("근거 E01가 스냅샷의 출처와 필드로 연결되지 않음", SmallResultCheck.reviewReason(BATCH, "005930", "EV-1",
				SNAPSHOT_ID, snapshot, result("005930", "EV-1", SNAPSHOT_ID, ref("S7", ROW + "/borrowings"))));
		// Unknown field, unknown source, row index out of range.
		for (Map<String, Object> bad : List.of(ref("S1", ROW + "/notAField"), ref("S99", ROW + "/borrowings"),
				ref("S1", "/sections/coreFinancials/rows/99/borrowings"))) {
			assertTrue(SmallResultCheck.reviewReason(BATCH, "005930", "EV-1", SNAPSHOT_ID, snapshot,
					result("005930", "EV-1", SNAPSHOT_ID, bad)).startsWith("근거 E01"), bad.toString());
		}
	}

	@Test
	void flagsConditionChecksThatDifferFromTheBatchList() {
		var withCondition = new EvaluationBatch("2026-W49", WINDOW.asOf(),
				List.of(new Condition("C1", "005930", "fixture criterion", "fixture evidence")));
		assertTrue(SmallResultCheck.reviewReason(withCondition, "005930", "EV-1", SNAPSHOT_ID, snapshot,
				result("005930", "EV-1", SNAPSHOT_ID)).contains("승인 조건"));
	}

	@Test
	void resolvesJsonPointersIncludingEscapes() {
		assertTrue(SmallResultCheck.resolves(snapshot, ROW + "/period"));
		assertTrue(SmallResultCheck.resolves(Map.of("a/b", Map.of("c~d", 1)), "/a~1b/c~0d"));
		assertFalse(SmallResultCheck.resolves(snapshot, "sections"));
		assertFalse(SmallResultCheck.resolves(snapshot, "/sections/coreFinancials/rows/01"));
	}

	static Map<String, Object> snapshot(String companyId) {
		try (var in = SmallResultCheckTest.class.getResourceAsStream("/snapshot/snapshot-real-" + companyId + ".json")) {
			return JsonMapper.builder().build().readValue(in, new TypeReference<Map<String, Object>>() {});
		} catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	static Map<String, Object> ref(String sourceId, String path) {
		return Map.of("sourceId", sourceId, "path", path);
	}

	/** Shape of the Processor fake Small result. */
	@SafeVarargs
	static Map<String, Object> result(String companyId, String evaluationId, String snapshotId, Map<String, Object>... refs) {
		Map<String, Object> result = new HashMap<>();
		result.put("meta", Map.of("contractVersion", 2, "batchId", BATCH.batchId(), "asOf", "2026-12-05T09:00:00+09:00",
				"variant", "D0", "timeMode", "STRICT"));
		result.put("companyId", companyId);
		result.put("evaluationId", evaluationId);
		result.put("snapshotId", snapshotId);
		result.put("comparability", Map.of("status", "COMPARABLE", "timeStatus", "VERIFIED", "conditionChecks", List.of()));
		result.put("evidence", List.of(Map.of("id", "E01", "references", List.of(refs))));
		result.put("metrics", SmallResultCheck.METRIC_UNITS.keySet().stream().sorted().map(SmallResultCheckTest::notAvailable)
				.toList());
		return result;
	}

	static Map<String, Object> notAvailable(String name) {
		Map<String, Object> metric = new HashMap<>();
		metric.put("name", name);
		metric.put("value", null);
		metric.put("period", null);
		metric.put("unit", null);
		metric.put("scope", null);
		metric.put("valueType", "NOT_AVAILABLE");
		metric.put("method", "산출 근거 없음");
		metric.put("evidenceIds", List.of());
		return metric;
	}
}
