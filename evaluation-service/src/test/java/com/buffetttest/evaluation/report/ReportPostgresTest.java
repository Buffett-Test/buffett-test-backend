package com.buffetttest.evaluation.report;

import static com.buffetttest.evaluation.store.StoreFixtures.BATCH;
import static com.buffetttest.evaluation.store.StoreFixtures.T0;
import static com.buffetttest.evaluation.store.StoreFixtures.largeResult;
import static com.buffetttest.evaluation.store.StoreFixtures.smallDocument;
import static com.buffetttest.evaluation.store.StoreFixtures.verdict;
import com.buffetttest.evaluation.IsolatedSchema;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.batch.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.client.EvaluationClients;
import com.buffetttest.evaluation.report.ReportService;
import com.buffetttest.evaluation.report.ReportStore;
import com.buffetttest.evaluation.report.ReportTest;
import com.buffetttest.evaluation.report.ReportTokens;
import com.buffetttest.evaluation.store.EvaluationBatchStore.TerminalResult;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.verification.SelectionVerification;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.evaluation.store.StoreFixtures;

/** Report issue, lookup and revocation against an isolated PostgreSQL schema. */
@EnabledIfEnvironmentVariable(named = "B02_TEST_JDBC_URL", matches = ".+")
class ReportPostgresTest {

	private static final OffsetDateTime CUTOFF = OffsetDateTime.parse("2026-12-21T09:00:00+09:00");

	private IsolatedSchema db;
	private JdbcClient jdbc;
	private TransactionTemplate transaction;
	private EvaluationBatchStore store;

	@BeforeEach
	void migrateIsolatedSchema() {
		db = IsolatedSchema.migrate("b02");
		jdbc = db.jdbc();
		transaction = db.transaction();
		store = new EvaluationBatchStore(jdbc, JsonMapper.builder().build());
		store.register(BATCH, LocalDate.parse("2026-12-18"));
	}

	@AfterEach
	void cleanIsolatedSchema() {
		if (db != null) {
			db.clean();
		}
	}

	@Test
	void aReportIsIssuedOnceFrozenLookedUpByTokenAndRevokedForGood() {
		pinAcknowledged("A", "SN-A", "EV-A", "JOB-A");
		Map<String, Object> documentA = smallDocument("A", "EV-A", "SN-A", "COMPARABLE");
		store.recordSmallResult("EV-A", new TerminalResult("COMPLETED", documentA, null, T0), null);
		begin(null, "SEL-1", BATCH.selectionRequest("SEL-1",
				List.of(new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED, documentA, null))), T0);
		store.saveSelectionJob(BATCH.batchId(), "SEL-1", "JOB-L1");
		Map<String, Object> result = new LinkedHashMap<>(largeResult("SEL-1", "FULL", "SELECTED",
				List.of(verdict("A", "EV-A", "CANDIDATE")), List.of()));
		result.put("candidates", List.of(Map.of("companyId", "A", "evaluationId", "EV-A", "selectionReason", "근거 [A/E01]")));
		var clients = org.mockito.Mockito.mock(EvaluationClients.class);
		org.mockito.Mockito.when(clients.getSnapshot("SN-A")).thenReturn(Map.of("snapshotId", "SN-A", "sources", List.of()));
		var reports = new ReportStore(jdbc, JsonMapper.builder().build());
		var clock = new java.util.concurrent.atomic.AtomicReference<>(CUTOFF.toInstant());
		var service = new ReportService(store, reports, clients, new ReportTokens(ReportTest.KEY), "https://buffett.example",
				new java.time.Clock() {
					public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
					public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
					public java.time.Instant instant() { return clock.get(); }
				});

		// Recorded but not verified as publishable: no report, also not by direct SQL.
		store.recordSelectionResult(BATCH.batchId(), "SEL-1", new TerminalResult("COMPLETED", result, null, T0.plusHours(1)),
				new SelectionVerification.Verification(false, false, List.of("fixture")));
		assertThrows(IllegalStateException.class, () -> service.issue(BATCH.batchId(), CUTOFF));
		assertTrue(service.publication(BATCH.batchId(), CUTOFF).isEmpty(), "a blocked result is held");
		assertThrows(DataAccessException.class, () -> reports.insert("RPT-x", BATCH.batchId(), "SEL-1", new byte[32],
				Map.of(), T0));

		begin("SEL-1", "SEL-2", BATCH.selectionRequest("SEL-2",
				List.of(new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED, documentA, null))), T0.plusHours(2));
		store.saveSelectionJob(BATCH.batchId(), "SEL-2", "JOB-L2");
		result.put("selectionId", "SEL-2");
		store.recordSelectionResult(BATCH.batchId(), "SEL-2", new TerminalResult("COMPLETED", result, null, T0.plusHours(3)),
				new SelectionVerification.Verification(true, false, List.of()));

		var issued = service.issue(BATCH.batchId(), CUTOFF);
		assertEquals(List.of("SEL-2", BATCH.batchId()), List.of(issued.selectionId(), issued.batchId()));
		assertTrue(issued.reportUrl().startsWith("https://buffett.example/r/"), issued.reportUrl());
		String token = issued.reportUrl().substring("https://buffett.example/r/".length());
		assertEquals(issued, service.issue(BATCH.batchId(), CUTOFF), "issuing again returns the same link");
		// B03-04: the publication carries the same selection and link, and its summary comes from the frozen report.
		var publication = service.publication(BATCH.batchId(), CUTOFF).orElseThrow();
		assertEquals(List.of("SEL-2", "CANDIDATES", issued.reportUrl()),
				List.of(publication.get("selectionId"), publication.get("kind"), publication.get("reportUrl")));
		assertEquals("A", ((Map<?, ?>) ((List<?>) publication.get("candidates")).getFirst()).get("companyId"));
		assertEquals(publication, service.publication(BATCH.batchId(), CUTOFF).orElseThrow());
		assertEquals(1, reports.reports(BATCH.batchId()).size());

		// The token opens the body as issued, with no expiry: years later it is the same.
		var body = service.lookup(token).orElseThrow();
		assertEquals("SEL-2", body.get("selectionId"));
		assertEquals(ReportStore.kst(issued.issuedAt()), body.get("issuedAt"));
		assertTrue(((String) body.get("issuedAt")).endsWith("+09:00"));
		assertEquals("A", ((Map<?, ?>) ((List<?>) body.get("candidates")).getFirst()).get("companyId"));
		clock.set(CUTOFF.plusYears(5).toInstant());
		assertEquals(body, service.lookup(token).orElseThrow());
		assertTrue(service.lookup(token.substring(1) + "A").isEmpty());
		assertTrue(service.lookup(new ReportTokens(ReportTest.KEY).token("RPT-unknown")).isEmpty());

		// The database keeps no token, and the frozen report cannot be rewritten or removed.
		assertEquals(0, jdbc.sql("SELECT count(*) FROM evaluation_report WHERE report::text LIKE :t OR encode(token_hash, 'escape') LIKE :t")
				.param("t", "%" + token + "%").query(Integer.class).single());
		for (String statement : List.of(
				"UPDATE evaluation_report SET report = '{}'",
				"UPDATE evaluation_report SET token_hash = sha256('x')",
				"UPDATE evaluation_report SET issued_at = now()",
				"UPDATE evaluation_report SET revoked_at = now()",
				"DELETE FROM evaluation_report",
				"TRUNCATE evaluation_report")) {
			assertThrows(DataAccessException.class, () -> jdbc.sql(statement).update(), statement);
		}

		// Revoked for good; a new issue makes a different link to the same result.
		assertTrue(service.revoke(issued.reportId(), "링크 유출 의심"));
		assertTrue(service.lookup(token).isEmpty());
		assertTrue(!service.revoke(issued.reportId(), "다시"));
		assertThrows(DataAccessException.class, () -> jdbc.sql(
				"UPDATE evaluation_report SET revoked_at = NULL, revoke_reason = NULL").update());
		var reissued = service.issue(BATCH.batchId(), CUTOFF);
		assertTrue(!reissued.reportUrl().equals(issued.reportUrl()));
		assertTrue(service.lookup(token).isEmpty());
		assertEquals("SEL-2", service.lookup(reissued.reportUrl().substring(reissued.reportUrl().lastIndexOf('/') + 1))
				.orElseThrow().get("selectionId"));
		var history = reports.reports(BATCH.batchId());
		assertEquals(Arrays.asList(issued.reportId(), "링크 유출 의심", reissued.reportId(), null),
				Arrays.asList(history.get(0).reportId(), history.get(0).revokeReason(), history.get(1).reportId(),
						history.get(1).revokeReason()));
	}

	private void begin(String expected, String selectionId, Map<String, Object> request, OffsetDateTime at) {
		StoreFixtures.begin(store, transaction, expected, selectionId, request, at);
	}

	private void pinAcknowledged(String companyId, String snapshotId, String evaluationId, String jobId) {
		StoreFixtures.pinAcknowledged(store, transaction, companyId, snapshotId, evaluationId, jobId);
	}
}
