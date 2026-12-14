package com.buffetttest.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * B02-03 against a running data service and Processor on loopback. The data service must hold the two real
 * architecture snapshots (asOf 2026-12-05 09:00 KST) and must not know company 999999. Runs only when
 * B02_LIVE_DATA_URL, B02_LIVE_PROCESSOR_URL and the isolated B02_TEST_JDBC_* variables are set.
 */
@EnabledIfEnvironmentVariable(named = "B02_LIVE_PROCESSOR_URL", matches = ".+")
class WeeklyEvaluationLiveTest {

	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-06"));
	private static final EvaluationBatch BATCH = new EvaluationBatch("2026-W49", WINDOW.asOf(), List.of());
	private static final Map<String, String> PINNED = Map.of("005930", "SN-dec8bf785b3f824c", "105560", "SN-546d6a2cec0e7e0f");
	private static final String UNKNOWN = "999999";
	/** Trading day of the two real snapshots: captured on 12/03 under the Thursday rule, before decision record §36 moved it to Friday. Earlier than the requested Friday, as after a holiday. */
	private static final LocalDate PRICE_DATE = LocalDate.parse("2026-12-03");

	private Flyway flyway;
	private JdbcClient jdbc;
	private EvaluationBatchStore store;
	private EvaluationClients clients;
	private boolean migrated;

	@BeforeEach
	void connect() {
		clients = new EvaluationClients(loopback("B02_LIVE_DATA_URL"), loopback("B02_LIVE_PROCESSOR_URL"));
		String url = env("B02_TEST_JDBC_URL");
		URI target = URI.create(url.substring("jdbc:".length()));
		if (!url.startsWith("jdbc:postgresql://") || !"127.0.0.1".equals(target.getHost()) || target.getPort() <= 5432
				|| !"/buffett_b02_test".equals(target.getPath()) || target.getRawQuery() != null) {
			throw new IllegalArgumentException("Use the isolated buffett_b02_test database on a dedicated loopback port");
		}
		String schema = "b02_live_" + UUID.randomUUID().toString().replace("-", "");
		flyway = Flyway.configure().dataSource(url, env("B02_TEST_JDBC_USER"), env("B02_TEST_JDBC_PASSWORD"))
				.schemas(schema).defaultSchema(schema).cleanDisabled(false).load();
		flyway.migrate();
		migrated = true;
		jdbc = JdbcClient.create(new DriverManagerDataSource(url + "?currentSchema=" + schema,
				env("B02_TEST_JDBC_USER"), env("B02_TEST_JDBC_PASSWORD")));
		store = new EvaluationBatchStore(jdbc, JsonMapper.builder().build());
	}

	@AfterEach
	void clean() {
		if (migrated) {
			flyway.clean();
		}
	}

	@Test
	void sundayRunPinsSnapshotsCollectsSmallResultsAndSubmitsLarge() throws InterruptedException {
		List<String> companies = List.of("005930", "105560", UNKNOWN);
		store.stageWeeklyPlan(new WeeklyEvaluationPlan(BATCH, WINDOW, PRICE_DATE, companies));
		Instant sundayNine = WINDOW.evaluationAt().toInstant();
		// Time flows from Sunday 09:00 KST so the collection deadline (Monday 06:00) is ahead.
		Clock clock = Clock.offset(Clock.systemUTC(), Duration.between(Instant.now(), sundayNine));
		var runner = new WeeklyEvaluationRunner(store, clients, clock, Thread::sleep, Duration.ofMillis(200), Duration.ofHours(3));
		var scheduler = new WeeklyEvaluationScheduler(store, runner, mock(WeeklyScreeningPlanner.class));

		scheduler.startWeeklyEvaluation(sundayNine);

		// Snapshot IDs from the data service are pinned per company; the unknown company has no target.
		var targets = jdbc.sql("""
				SELECT target.company_id, target.snapshot_id, target.evaluation_id, attempt.job_id
				FROM evaluation_batch_target target
				JOIN evaluation_batch_small_attempt attempt ON attempt.evaluation_id = target.evaluation_id
				ORDER BY target.company_id
				""").query((rs, i) -> List.of(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
		assertEquals(2, targets.size());
		for (List<String> row : targets) {
			assertEquals(PINNED.get(row.get(0)), row.get(1));
			Map<String, Object> small = clients.getJob(row.get(3));
			assertEquals("COMPLETED", small.get("status"));
			Map<?, ?> result = (Map<?, ?>) small.get("result");
			assertEquals(row.get(2), result.get("evaluationId"));
			assertEquals(row.get(1), result.get("snapshotId"));
			// Processor returns the existing job for a repeated evaluationId.
			Map<String, Object> snapshot = clients.getSnapshot(row.get(1));
			assertEquals(row.get(3), clients.submitSmall(BATCH, row.get(0), row.get(2), row.get(1), snapshot));
			System.out.printf("B02-03 live Small %s snapshot=%s evaluation=%s job=%s status=%s comparability=%s%n",
					row.get(0), row.get(1), row.get(2), row.get(3), small.get("status"),
					((Map<?, ?>) result.get("comparability")).get("status"));
		}

		String selectionId = jdbc.sql("SELECT current_selection_id FROM evaluation_batch WHERE batch_id = :batch")
				.param("batch", BATCH.batchId()).query(String.class).single();
		assertNotNull(selectionId);
		Map<String, Object> large = runner.currentSelectionJob(BATCH, selectionId);
		for (int i = 0; i < 150 && !"COMPLETED".equals(large.get("status")) && !"FAILED".equals(large.get("status")); i++) {
			Thread.sleep(200);
			large = runner.currentSelectionJob(BATCH, selectionId);
		}
		assertEquals("COMPLETED", large.get("status"), String.valueOf(large.get("error")));
		Map<?, ?> result = (Map<?, ?>) large.get("result");
		Map<?, ?> counts = (Map<?, ?>) result.get("counts");
		assertEquals(3, counts.get("total"));
		assertEquals(1, counts.get("notEvaluated"));
		assertEquals(0, counts.get("reviewRequired"));
		assertEquals("PARTIAL", result.get("completion"));
		Map<?, ?> unknown = ((List<?>) result.get("notCompared")).stream().map(Map.class::cast)
				.filter(row -> UNKNOWN.equals(row.get("companyId"))).findFirst().orElseThrow();
		assertEquals("NOT_EVALUATED", unknown.get("status"));
		assertNull(unknown.get("evaluationId"));
		System.out.printf("B02-03 live Large selection=%s job=%s completion=%s batchResult=%s counts=%s notCompared=%s%n",
				selectionId, large.get("jobId"), result.get("completion"), result.get("batchResult"), counts,
				result.get("notCompared"));
		assertTrue(BATCH.matchesMeta(result.get("meta")));

		// B02-04: both Small results and the Large result are in the internal record, stored by the cutoff.
		var smalls = store.smallHistory(BATCH.batchId());
		assertEquals(2, smalls.size());
		smalls.forEach(attempt -> assertEquals(List.of("COMPLETED", true), List.of(attempt.status(), attempt.current())));
		var recorded = store.currentSelectionRecordedBy(BATCH.batchId(), WINDOW.publicationCutoff()).orElseThrow();
		assertEquals(selectionId, recorded.selectionId());
		assertEquals(result, recorded.result());
		System.out.printf("B02-04 live record small=%s selection=%s%n", smalls,
				store.selectionHistory(BATCH.batchId(), WINDOW.publicationCutoff()));

		// B03-01: Small attempts keep the pinned snapshot and the provisional comparability; the Large result of the
		// real worker splits into one final outcome per entry, each tied to that Small attempt and snapshot.
		smalls.forEach(attempt -> {
			assertEquals(PINNED.get(attempt.companyId()), attempt.snapshotId());
			assertNotNull(attempt.comparabilityStatus());
		});
		var first = store.selectionHistory(BATCH.batchId(), WINDOW.publicationCutoff()).getFirst();
		assertEquals(List.of("PARTIAL", String.valueOf(result.get("batchResult"))),
				List.of(first.completion(), first.batchResult()));
		assertNull(first.outcomeIssue());
		// B03-02: the worker's counts and flags agree with the service's own recomputation; PARTIAL is not publishable.
		assertEquals(List.of(), first.verificationIssues());
		assertEquals(List.of(false, false), List.of(first.publishable(), first.normalZeroCandidates()));
		assertEquals(List.of(false, false), List.of(recorded.publishable(), recorded.normalZeroCandidates()));
		var firstEntries = store.selectionEntries(selectionId);
		assertEquals(companies, firstEntries.stream().map(EvaluationBatchStore.SelectionEntryRecord::companyId).toList());
		for (var entry : firstEntries) {
			assertNotNull(entry.outcome(), entry.companyId());
			if (UNKNOWN.equals(entry.companyId())) {
				assertEquals(List.of("NOT_EVALUATED", "NOT_EVALUATED"), List.of(entry.runStatus(), entry.outcome()));
				assertNull(entry.evaluationId());
			} else {
				assertEquals(PINNED.get(entry.companyId()), entry.snapshotId());
			}
		}
		System.out.printf("B03-01 live entries %s%n", firstEntries);

		// B02-04: reselection on the same batch, pinned snapshots and current Small attempts with a new selectionId.
		var again = runner.reselect(BATCH, selectionId).orElseThrow();
		assertTrue(!again.selectionId().equals(selectionId));
		again.entries().stream().filter(entry -> entry.runStatus() == EvaluationBatch.RunStatus.COMPLETED)
				.forEach(entry -> assertEquals(PINNED.get(entry.companyId()), entry.expectedSnapshotId()));
		var reselected = runner.recordSelection(BATCH, again.selectionId(), clock.instant().plusSeconds(30)).orElseThrow();
		assertEquals("COMPLETED", reselected.status());
		var history = store.selectionHistory(BATCH.batchId(), WINDOW.publicationCutoff());
		assertEquals(2, history.size());
		assertEquals(List.of(false, true), history.stream().map(EvaluationBatchStore.SelectionAttempt::current).toList());
		assertTrue(!history.get(1).jobId().equals(history.get(0).jobId()));
		System.out.printf("B02-04 live reselection %s -> %s job=%s%n", selectionId, again.selectionId(), again.jobId());

		// B03-01: the reselection adds its own entries and outcomes; the first selection's record is unchanged.
		assertEquals(firstEntries, store.selectionEntries(selectionId));
		assertEquals(result, store.selectionResult(selectionId).orElseThrow().result());
		assertNull(history.get(1).outcomeIssue());
		assertTrue(store.selectionEntries(again.selectionId()).stream().allMatch(entry -> entry.outcome() != null));
		System.out.printf("B03-01 live reselection entries %s%n", store.selectionEntries(again.selectionId()));
	}

	private static String loopback(String name) {
		String url = env(name);
		if (!"127.0.0.1".equals(URI.create(url).getHost())) {
			throw new IllegalArgumentException(name + " must point to a local loopback service");
		}
		return url;
	}

	private static String env(String name) {
		String value = System.getenv(name);
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(name + " is required");
		}
		return value;
	}
}
