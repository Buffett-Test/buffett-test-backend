package com.buffetttest.evaluation.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.client.NotificationClient;
import com.buffetttest.evaluation.publication.PublicationRecords;
import com.buffetttest.evaluation.report.ReportStore;
import com.buffetttest.evaluation.run.BatchRuns;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SelectionAttempt;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SmallAttempt;
import com.buffetttest.evaluation.store.EvaluationBatchStore.TerminalResult;


/** {@code GET /admin/weekly/status}: one week at a glance for the admin chat, without links or tokens (backend #50). */
class WeeklyStatusTest {

	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
	private static final String BATCH = "2026-W51";
	private static final OffsetDateTime T = OffsetDateTime.parse("2026-12-20T00:00:00Z");

	private final EvaluationBatchStore store = mock(EvaluationBatchStore.class);
	private final PublicationRecords records = mock(PublicationRecords.class);
	private final ReportStore reports = mock(ReportStore.class);
	private final NotificationClient notification = mock(NotificationClient.class);
	private final BatchRuns runs = new BatchRuns();
	private final WeeklyStatus status = new WeeklyStatus(store, records, reports, notification, runs);

	{
		when(records.batchScheduledAt(WINDOW.evaluationAt())).thenReturn(Optional.of(BATCH));
		when(store.weeklyBatch(BATCH)).thenReturn(Optional.of(new EvaluationBatchStore.WeeklyBatch(
				new EvaluationBatch(BATCH, WINDOW.asOf(), List.of()), LocalDate.parse("2026-12-18"), T)));
		when(store.planCompanies(BATCH)).thenReturn(List.of("A", "B", "C", "D"));
		when(reports.companyNames(BATCH)).thenReturn(Map.of("A", "에이", "B", "비"));
		when(store.smallHistory(BATCH)).thenReturn(List.of(
				small("A", "EV-A", "JOB-A", "COMPLETED", true),
				small("B", "EV-B1", "JOB-B1", "FAILED", false),
				small("B", "EV-B2", "JOB-B2", "FAILED", true),
				small("C", "EV-C", "JOB-C", null, true)));
		when(store.smallResult("EV-B2")).thenReturn(Optional.of(new TerminalResult("FAILED", null,
				Map.of("code", "LLM_UNAVAILABLE"), T)));
	}

	@Test
	void aWeekWithoutABatchIsNotFound() {
		assertTrue(status.of(new WeeklyEvaluationWindow(LocalDate.parse("2026-12-27"))).isEmpty());
	}

	@Test
	void eachCompanyShowsItsCurrentSmallAttemptAndHowManyAttemptsItHad() {
		var body = status.of(WINDOW).orElseThrow();

		assertEquals(BATCH, body.get("batchId"));
		assertEquals("2026-12-19T09:00:00+09:00", body.get("asOf"));
		assertEquals("2026-12-18", body.get("priceDate"));
		assertEquals("2026-12-20T09:00:00+09:00", body.get("claimedAt"));
		assertEquals("2026-12-21T09:00:00+09:00", body.get("publicationCutoff"));
		assertEquals(false, body.get("running"));
		var small = map(body.get("small"));
		assertEquals(4, small.get("total"));
		assertEquals(1, small.get("completed"));
		assertEquals(1, small.get("failed"));
		assertEquals(1, small.get("pending"));
		assertEquals(1, small.get("notSubmitted"));
		var companies = list(small.get("companies"));
		assertEquals(row("A", "에이", "COMPLETED", 1, null), companies.get(0));
		assertEquals(row("B", "비", "FAILED", 2, "LLM_UNAVAILABLE"), companies.get(1));
		assertEquals(row("C", null, "PENDING", 1, null), companies.get(2));
		assertEquals(row("D", null, "NOT_SUBMITTED", 0, null), companies.get(3));
	}

	@Test
	void beforeTheDecisionThereIsNoPublicationAndTheNotificationServiceIsNotAsked() {
		when(store.selectionHistory(BATCH, WINDOW.publicationCutoff())).thenReturn(List.of(
				selection("SEL-1", "FAILED", false), selection("SEL-2", null, true)));

		var body = status.of(WINDOW).orElseThrow();

		assertNull(body.get("publication"));
		assertNull(body.get("notification"));
		var selections = list(body.get("selections"));
		assertEquals(List.of("SEL-1", "SEL-2"), selections.stream().map(s -> s.get("selectionId")).toList());
		assertEquals(true, selections.get(1).get("current"));
		verify(notification, never()).publicationStatus(org.mockito.ArgumentMatchers.anyString());
	}

	@Test
	void afterTheDecisionItShowsTheDecisionTheChannelPostAndTheReportsWithoutLinks() {
		OffsetDateTime decided = OffsetDateTime.parse("2026-12-21T00:00:00Z");
		when(records.find(BATCH)).thenReturn(Optional.of(new PublicationRecords.Decision(BATCH, "CANDIDATES", "SEL-2",
				null, null, Map.of("reportUrl", "https://example/r/secret"), decided, decided, null)));
		when(store.selectionHistory(BATCH, decided)).thenReturn(List.of(selection("SEL-2", "COMPLETED", true)));
		when(notification.publicationStatus("SEL-2")).thenReturn(Optional.of(Map.of("selectionId", "SEL-2",
				"status", "POSTED", "postedAt", "2026-12-21T09:00:05+09:00", "attempts", 1, "resends", 0)));
		when(reports.reports(BATCH)).thenReturn(List.of(new ReportStore.ReportRecord("RPT-1", BATCH, "SEL-2", decided,
				null, null)));

		var body = status.of(WINDOW).orElseThrow();

		var publication = map(body.get("publication"));
		assertEquals("CANDIDATES", publication.get("decision"));
		assertEquals(true, publication.get("delivered"));
		assertEquals("2026-12-21T09:00:00+09:00", publication.get("decidedAt"));
		assertEquals("POSTED", map(body.get("notification")).get("status"));
		assertEquals("RPT-1", list(body.get("reports")).getFirst().get("reportId"));
		assertFalse(body.toString().contains("secret"), "no report link or token");
		assertFalse(body.toString().contains("/r/"), "no report link or token");
	}

	@Test
	void aHeldWeekShowsItsReasonAndTheNotificationServiceIsNotAsked() {
		OffsetDateTime decided = OffsetDateTime.parse("2026-12-21T00:00:00Z");
		when(records.find(BATCH)).thenReturn(Optional.of(new PublicationRecords.Decision(BATCH, "HELD", "SEL-2",
				"NOT_VERIFIED", List.of("검산 실패"), null, decided, null, null)));

		var body = status.of(WINDOW).orElseThrow();

		assertEquals("NOT_VERIFIED", map(body.get("publication")).get("holdReason"));
		assertNull(body.get("notification"));
		verify(notification, never()).publicationStatus(org.mockito.ArgumentMatchers.anyString());
	}

	@Test
	void aNotificationServiceThatCannotBeReadIsSaidSo() {
		OffsetDateTime decided = OffsetDateTime.parse("2026-12-21T00:00:00Z");
		when(records.find(BATCH)).thenReturn(Optional.of(new PublicationRecords.Decision(BATCH, "NO_CANDIDATES", "SEL-2",
				null, null, Map.of(), decided, decided, null)));
		when(notification.publicationStatus("SEL-2")).thenThrow(new IllegalStateException("down"));

		var body = status.of(WINDOW).orElseThrow();

		assertNull(body.get("notification"));
		assertEquals("UNAVAILABLE", body.get("notificationError"));
	}

	@Test
	void aRunInProgressIsShown() {
		runs.start(BATCH, BatchRuns.Kind.RECOVERY);

		assertEquals(true, status.of(WINDOW).orElseThrow().get("running"));
	}

	private static SmallAttempt small(String company, String evaluationId, String jobId, String status, boolean current) {
		return new SmallAttempt(company, evaluationId, jobId, status, null, status == null ? null : T, current, "SN-" + company,
				null, null);
	}

	private static SelectionAttempt selection(String id, String status, boolean current) {
		return new SelectionAttempt(id, "JOB-" + id, T, status, status == null ? null : T, current, current,
				status != null, "COMPLETED".equals(status) ? "FULL" : null, "COMPLETED".equals(status) ? "SELECTED" : null,
				null, "COMPLETED".equals(status) ? true : null, "COMPLETED".equals(status) ? false : null, null);
	}

	private static Map<String, Object> row(String company, String name, String status, int attempts, String errorCode) {
		var row = new java.util.LinkedHashMap<String, Object>();
		row.put("companyId", company);
		row.put("name", name);
		row.put("status", status);
		row.put("attempts", attempts);
		row.put("reviewReason", null);
		row.put("errorCode", errorCode);
		return row;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> map(Object value) {
		return (Map<String, Object>) value;
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> list(Object value) {
		return (List<Map<String, Object>>) value;
	}
}
