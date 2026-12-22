package com.buffetttest.evaluation.screening;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.evaluation.IsolatedSchema;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.report.ReportStore;
import com.buffetttest.evaluation.store.EvaluationBatchStore;

/** B09-04: jsonb reorders keys and rewrites numbers; the record must restore the selection after that too. */
@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class ScreeningRecordPostgresTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test
	void theRecordReadBackFromTheWeeklyPlanRestoresTheSelection() {
		IsolatedSchema db = IsolatedSchema.migrate("b09");
		try {
			var result = WeeklyScreeningTest.select(ScreeningRecordTest.universe(), ScreeningRecordTest.failed(),
					ScreeningRecordTest.previous());
			var window = WeeklyScreeningTest.WINDOW;
			var plan = new WeeklyEvaluationPlan(new EvaluationBatch(window.batchId(), window.asOf(), List.of()), window,
					result.input().priceDate(), result.companyIds());
			var store = new EvaluationBatchStore(db.jdbc(), JSON);
			db.transaction().executeWithoutResult(status -> store.stageWeeklyPlan(plan, result.record()));

			Map<String, Object> stored = JSON.readValue(
					db.jdbc().sql("SELECT screening::text FROM evaluation_weekly_plan WHERE batch_id = :b")
							.param("b", window.batchId()).query(String.class).single(),
					new TypeReference<Map<String, Object>>() {});

			assertEquals(result.companyIds(), ScreeningRecordTest.restoreFromScores(stored));
			assertEquals(result.companyIds(), WeeklyScreening.select(ScreeningRecordTest.inputOf(stored),
					ScreeningRecordTest.previousInput(stored)).companyIds());
			// The report still takes the names of the selected companies only, not those of the whole record.
			Map<String, String> names = new HashMap<>();
			result.companyIds().forEach(id -> names.put(id, id));
			assertEquals(names, new ReportStore(db.jdbc(), JSON).companyNames(window.batchId()));
		} finally {
			db.clean();
		}
	}
}
