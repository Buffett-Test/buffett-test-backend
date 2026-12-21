package com.buffetttest.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

import java.net.URI;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

/** Admin status (backend #50) against an isolated PostgreSQL schema, as the other B02 history tests. */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class AdminOperationsPostgresTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
	private static final EvaluationBatch BATCH = new EvaluationBatch("2026-W51", WINDOW.asOf(),
			List.of(new EvaluationBatch.Condition("C1", "ALL", "부채비율 낮음", "재무제표")));

	private Flyway flyway;
	private boolean migrated;
	private EvaluationBatchStore store;
	private WeeklyStatus status;

	@BeforeEach
	void setUp() {
		String url = System.getenv("B02_TEST_JDBC_URL");
		URI target = URI.create(url.substring("jdbc:".length()));
		if (!url.startsWith("jdbc:postgresql://") || !"127.0.0.1".equals(target.getHost()) || target.getPort() <= 5432
				|| !"/buffett_b02_test".equals(target.getPath())) {
			throw new IllegalArgumentException("Use the isolated buffett_b02_test database on a dedicated loopback port");
		}
		String user = System.getenv("B02_TEST_JDBC_USER");
		String password = System.getenv("B02_TEST_JDBC_PASSWORD");
		String schema = "b50_" + UUID.randomUUID().toString().replace("-", "");
		flyway = Flyway.configure().dataSource(url, user, password).schemas(schema).defaultSchema(schema)
				.cleanDisabled(false).load();
		flyway.migrate();
		migrated = true;
		JdbcClient jdbc = JdbcClient.create(new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password));
		store = new EvaluationBatchStore(jdbc, JSON);
		store.stageWeeklyPlan(new WeeklyEvaluationPlan(BATCH, WINDOW, LocalDate.parse("2026-12-18"), List.of("A", "B")));
		status = new WeeklyStatus(store, new PublicationRecords(jdbc, JSON), new ReportStore(jdbc, JSON),
				mock(NotificationClient.class), new BatchRuns());
	}

	@AfterEach
	void tearDown() {
		if (migrated) {
			flyway.clean();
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
