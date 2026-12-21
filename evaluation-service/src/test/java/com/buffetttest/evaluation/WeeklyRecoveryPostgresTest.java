package com.buffetttest.evaluation;

import static com.buffetttest.evaluation.SmallResultCheckTest.BATCH;
import static com.buffetttest.evaluation.SmallResultCheckTest.SNAPSHOT_ID;
import static com.buffetttest.evaluation.SmallResultCheckTest.WINDOW;
import static com.buffetttest.evaluation.SmallResultCheckTest.ref;
import static com.buffetttest.evaluation.SmallResultCheckTest.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

import com.buffetttest.evaluation.WeeklyEvaluationRunner.SmallSubmission;

/**
 * Backend #50 recovery end to end against an isolated PostgreSQL schema, with the real runner and store and a stand-in
 * Processor: a week whose Small failed for one company and whose selection failed is evaluated again in the same batch.
 */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class WeeklyRecoveryPostgresTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final String SAMSUNG = "005930";
	private static final String KB = "105560";
	private static final String KB_SNAPSHOT = "SN-546d6a2cec0e7e0f";
	private static final LocalDate PRICE_DATE = LocalDate.parse("2026-12-03");
	private static final String ROW = "/sections/coreFinancials/rows/0";

	private Flyway flyway;
	private boolean migrated;
	private JdbcClient jdbc;
	private EvaluationBatchStore store;
	private PublicationRecords records;
	private WeeklyEvaluationRunner runner;
	private final EvaluationClients clients = mock(EvaluationClients.class);
	private final NotificationClient notification = mock(NotificationClient.class);
	private final AtomicReference<Instant> now = new AtomicReference<>(WINDOW.evaluationAt().toInstant());
	private final List<Runnable> background = new ArrayList<>();
	private WeeklyRecovery recovery;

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
		jdbc = JdbcClient.create(new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password));
		store = new EvaluationBatchStore(jdbc, JSON);
		records = new PublicationRecords(jdbc, JSON);
		Clock clock = new Clock() {
			public ZoneId getZone() { return ZoneOffset.UTC; }
			public Clock withZone(ZoneId zone) { return this; }
			public Instant instant() { return now.get(); }
		};
		runner = new WeeklyEvaluationRunner(store, clients, clock, duration -> now.set(now.get().plus(duration)),
				Duration.ofMinutes(1), Duration.ofHours(3), Duration.ofHours(24), Duration.ofMinutes(5));
		recovery = new WeeklyRecovery(store, records, runner, notification, new BatchRuns(), clock, background::add,
				Duration.ofHours(3));
		when(clients.getSnapshot(SNAPSHOT_ID)).thenReturn(SmallResultCheckTest.snapshot(SAMSUNG));
		when(clients.getSnapshot(KB_SNAPSHOT)).thenReturn(SmallResultCheckTest.snapshot(KB));
		firstRun();
	}

	@AfterEach
	void tearDown() {
		if (migrated) {
			flyway.clean();
		}
	}

	/** Samsung's Small fails, KB completes, and the first selection fails. */
	private void firstRun() {
		store.stageWeeklyPlan(new WeeklyEvaluationPlan(BATCH, WINDOW, PRICE_DATE, List.of(SAMSUNG, KB)));
		store.claimWeeklyPlan(WINDOW, WINDOW.evaluationAt()).orElseThrow();
		when(clients.submitSmall(eq(BATCH), eq(SAMSUNG), anyString(), eq(SNAPSHOT_ID), anyMap())).thenReturn("JOB-S");
		when(clients.submitSmall(eq(BATCH), eq(KB), anyString(), eq(KB_SNAPSHOT), anyMap())).thenReturn("JOB-K");
		Map<String, SmallSubmission> submissions = runner.startSmallBatch(BATCH, Map.of(SAMSUNG, SNAPSHOT_ID, KB, KB_SNAPSHOT));
		when(clients.getJob("JOB-S")).thenReturn(Map.of("jobId", "JOB-S", "status", "FAILED",
				"error", Map.of("code", "LLM_UNAVAILABLE", "message", "fixture")));
		when(clients.getJob("JOB-K")).thenAnswer(call -> completed("JOB-K", KB));
		var entries = runner.collectSmallResults(BATCH, List.of(SAMSUNG, KB), submissions, now.get());
		when(clients.submitSelection(anyMap())).thenReturn("JOB-L1");
		runner.submitSelection(BATCH, null, "SEL-1", entries);
		when(clients.getJob("JOB-L1")).thenReturn(Map.of("jobId", "JOB-L1", "status", "FAILED",
				"error", Map.of("code", "LLM_UNAVAILABLE", "message", "fixture")));
		runner.recordSelection(BATCH, "SEL-1", now.get());
	}

	@Test
	void theFailedCompanyIsEvaluatedAgainAndTheWeekSelectedAgainInTheSameBatchKeepingEveryEarlierAttempt() {
		String failedEvaluation = store.smallTarget(BATCH.batchId(), SAMSUNG).evaluationId();
		when(clients.submitSmall(eq(BATCH), eq(SAMSUNG), anyString(), eq(SNAPSHOT_ID), anyMap())).thenReturn("JOB-S2");
		when(clients.getJob("JOB-S2")).thenAnswer(call -> completed("JOB-S2", SAMSUNG));
		when(clients.submitSelection(anyMap())).thenReturn("JOB-L2");
		when(clients.getJob("JOB-L2")).thenReturn(Map.of("jobId", "JOB-L2", "status", "FAILED",
				"error", Map.of("code", "OUTPUT_INVALID", "message", "fixture")));
		// The admin recovers after the first run, so the reselection begins later and orders after SEL-1.
		now.set(now.get().plusSeconds(60));

		assertEquals(new WeeklyRecovery.Started(BATCH.batchId(), List.of(SAMSUNG), List.of()), recovery.start(WINDOW));
		background.getFirst().run();

		var samsung = store.smallTarget(BATCH.batchId(), SAMSUNG);
		assertNotEquals(failedEvaluation, samsung.evaluationId(), "a new evaluationId on the same snapshot");
		assertEquals(SNAPSHOT_ID, samsung.snapshotId());
		assertEquals("COMPLETED", store.smallResult(samsung.evaluationId()).orElseThrow().status());
		assertEquals("FAILED", store.smallResult(failedEvaluation).orElseThrow().status(), "the failed attempt stays");
		var history = store.selectionHistory(BATCH.batchId(), WINDOW.publicationCutoff());
		assertEquals(2, history.size());
		assertEquals("SEL-1", history.getFirst().selectionId());
		var current = history.getLast();
		assertEquals(true, current.current());
		assertEquals(List.of("COMPLETED", "COMPLETED"), store.selectionEntries(current.selectionId()).stream()
				.map(EvaluationBatchStore.SelectionEntryRecord::runStatus).toList());
		ArgumentCaptor<Map<String, Object>> alert = ArgumentCaptor.forClass(Map.class);
		verify(notification).alert(alert.capture());
		assertEquals("RECOVERY_FINISHED", alert.getValue().get("kind"));
		assertEquals(current.selectionId(), alert.getValue().get("selectionId"));
		assertEquals(2, alert.getValue().get("evaluated"));
		assertEquals(2, alert.getValue().get("total"));
		assertEquals("FAILED", alert.getValue().get("selectionStatus"));
		assertEquals(false, alert.getValue().get("publishable"));
	}

	@Test
	void aWeekDecidedWhileSmallRanIsNotSelectedAgain() {
		when(clients.submitSmall(eq(BATCH), eq(SAMSUNG), anyString(), eq(SNAPSHOT_ID), anyMap())).thenAnswer(call -> {
			records.insert(new PublicationRecords.Decision(BATCH.batchId(), "HELD", null, "NO_RESULT_BY_CUTOFF", List.of(),
					null, now.get().atOffset(ZoneOffset.UTC), null, null));
			return "JOB-S2";
		});
		when(clients.getJob("JOB-S2")).thenAnswer(call -> completed("JOB-S2", SAMSUNG));

		recovery.start(WINDOW);
		background.getFirst().run();

		assertEquals(1, store.selectionHistory(BATCH.batchId(), WINDOW.publicationCutoff()).size());
		ArgumentCaptor<Map<String, Object>> alert = ArgumentCaptor.forClass(Map.class);
		verify(notification).alert(alert.capture());
		assertEquals("NOT_STARTED", alert.getValue().get("selectionStatus"));
		assertEquals("ALREADY_DECIDED", alert.getValue().get("reason"));
		assertEquals(2, alert.getValue().get("evaluated"));
	}

	private Map<String, Object> completed(String jobId, String companyId) {
		var target = store.smallTarget(BATCH.batchId(), companyId);
		return Map.of("jobId", jobId, "status", "COMPLETED",
				"result", result(companyId, target.evaluationId(), target.snapshotId(), ref("S1", ROW + "/borrowings")));
	}
}
