package com.buffetttest.evaluation.store;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.transaction.support.TransactionTemplate;
import com.buffetttest.evaluation.batch.EvaluationBatch;

/** Stored Small and Large records for the 2026-W51 batch, as the history tests write them. */
public final class StoreFixtures {

	public static final EvaluationBatch BATCH = new EvaluationBatch("2026-W51",
			OffsetDateTime.parse("2026-12-19T09:00:00+09:00"), List.of());

	public static final OffsetDateTime T0 = OffsetDateTime.parse("2026-12-20T12:00:00+09:00");

	public static final Map<String, Object> META = Map.of("contractVersion", 2, "batchId", "2026-W51",
			"asOf", "2026-12-19T09:00:00+09:00", "variant", "D0", "timeMode", "STRICT");

	private StoreFixtures() {}

	public static void begin(EvaluationBatchStore store, TransactionTemplate transaction, String expected, String selectionId,
			Map<String, Object> request, OffsetDateTime at) {
		transaction.executeWithoutResult(status -> store.beginSelection(BATCH.batchId(), expected, selectionId, request, at));
	}

	public static void pinAcknowledged(EvaluationBatchStore store, TransactionTemplate transaction, String companyId,
			String snapshotId, String evaluationId, String jobId) {
		transaction.executeWithoutResult(status -> store.pinSmall(BATCH.batchId(), companyId, snapshotId, evaluationId));
		store.saveSmallJob(evaluationId, jobId);
	}

	public static Map<String, Object> largeResult(String selectionId, String completion, String batchResult,
			List<Map<String, Object>> verdicts, List<Map<String, Object>> notCompared) {
		return Map.of("meta", META, "selectionId", selectionId, "completion", completion, "batchResult", batchResult,
				"verdicts", verdicts, "notCompared", notCompared, "candidates", List.of());
	}

	public static Map<String, Object> verdict(String companyId, String evaluationId, String verdict) {
		return Map.of("companyId", companyId, "evaluationId", evaluationId, "verdict", verdict, "reason", "fixture");
	}

	public static Map<String, Object> smallDocument(String companyId, String evaluationId, String snapshotId, String comparability) {
		return Map.of("meta", META, "companyId", companyId, "evaluationId", evaluationId, "snapshotId", snapshotId,
				"comparability", Map.of("status", comparability, "timeStatus", "VERIFIED", "reason", "fixture"));
	}
}
