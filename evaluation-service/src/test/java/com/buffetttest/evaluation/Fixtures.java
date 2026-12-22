package com.buffetttest.evaluation;

import java.io.IOException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.verification.SmallResultCheck;

/** Shared test data: the 2026-W49 batch and the real Samsung Electronics snapshot from architecture examples (origin/main 3017ee5). */
public final class Fixtures {

	public static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-06"));
	public static final EvaluationBatch BATCH = new EvaluationBatch("2026-W49", WINDOW.asOf(), List.of());
	public static final String SNAPSHOT_ID = "SN-dec8bf785b3f824c";

	private Fixtures() {}

	public static Map<String, Object> snapshot(String companyId) {
		try (var in = Fixtures.class.getResourceAsStream("/snapshot/snapshot-real-" + companyId + ".json")) {
			return JsonMapper.builder().build().readValue(in, new TypeReference<Map<String, Object>>() {});
		} catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	public static Map<String, Object> ref(String sourceId, String path) {
		return Map.of("sourceId", sourceId, "path", path);
	}

	/** Shape of the Processor fake Small result. */
	@SafeVarargs
	public static Map<String, Object> result(String companyId, String evaluationId, String snapshotId,
			Map<String, Object>... refs) {
		Map<String, Object> result = new HashMap<>();
		result.put("meta", Map.of("contractVersion", 2, "batchId", BATCH.batchId(), "asOf", "2026-12-05T09:00:00+09:00",
				"variant", "D0", "timeMode", "STRICT"));
		result.put("companyId", companyId);
		result.put("evaluationId", evaluationId);
		result.put("snapshotId", snapshotId);
		result.put("comparability", Map.of("status", "COMPARABLE", "timeStatus", "VERIFIED", "conditionChecks", List.of()));
		result.put("evidence", List.of(Map.of("id", "E01", "references", List.of(refs))));
		result.put("metrics", SmallResultCheck.METRIC_UNITS.keySet().stream().sorted().map(Fixtures::notAvailable).toList());
		return result;
	}

	public static Map<String, Object> notAvailable(String name) {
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
