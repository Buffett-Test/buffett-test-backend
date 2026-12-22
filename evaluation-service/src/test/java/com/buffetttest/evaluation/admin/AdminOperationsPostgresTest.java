package com.buffetttest.evaluation.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.client.NotificationClient;
import com.buffetttest.evaluation.publication.PublicationRecords;
import com.buffetttest.evaluation.report.ReportStore;
import com.buffetttest.evaluation.run.BatchRuns;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.IsolatedSchema;

/** Admin status (backend #50) against an isolated PostgreSQL schema, as the other B02 history tests. */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class AdminOperationsPostgresTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
	private static final EvaluationBatch BATCH = new EvaluationBatch("2026-W51", WINDOW.asOf(),
			List.of(new EvaluationBatch.Condition("C1", "ALL", "부채비율 낮음", "재무제표")));

	private IsolatedSchema db;
	private EvaluationBatchStore store;
	private WeeklyStatus status;

	@BeforeEach
	void setUp() {
		db = IsolatedSchema.migrate("b50");
		JdbcClient jdbc = db.jdbc();
		store = new EvaluationBatchStore(jdbc, JSON);
		store.stageWeeklyPlan(new WeeklyEvaluationPlan(BATCH, WINDOW, LocalDate.parse("2026-12-18"), List.of("A", "B")));
		status = new WeeklyStatus(store, new PublicationRecords(jdbc, JSON), new ReportStore(jdbc, JSON),
				mock(NotificationClient.class), new BatchRuns());
	}

	@AfterEach
	void tearDown() {
		if (db != null) {
			db.clean();
		}
	}

	@Test
	void theWeeklyBatchCarriesItsConditionsTradingDayAndClaimTime() {
		var before = store.weeklyBatch("2026-W51").orElseThrow();
		assertEquals(BATCH, before.batch());
		assertEquals(LocalDate.parse("2026-12-18"), before.priceDate());
		assertNull(before.claimedAt());

		OffsetDateTime claimedAt = WINDOW.evaluationAt();
		store.claimWeeklyPlan(WINDOW, claimedAt).orElseThrow();
		assertEquals(claimedAt.toInstant(), store.weeklyBatch("2026-W51").orElseThrow().claimedAt().toInstant());
	}

	@Test
	void aClaimedWeekWithNothingSubmittedYetShowsEveryCompanyAsNotSubmitted() {
		store.claimWeeklyPlan(WINDOW, WINDOW.evaluationAt()).orElseThrow();
		store.pinSmall("2026-W51", "A", "SN-A", "EV-A");

		var body = status.of(WINDOW).orElseThrow();

		assertEquals("2026-12-20T09:00:00+09:00", body.get("claimedAt"));
		@SuppressWarnings("unchecked")
		var small = (Map<String, Object>) body.get("small");
		assertEquals(2, small.get("notSubmitted"));
		assertNull(body.get("publication"));
		assertEquals(List.of(), body.get("selections"));
		assertEquals(List.of(), body.get("reports"));
	}
}
