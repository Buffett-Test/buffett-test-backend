package com.buffetttest.evaluation.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.report.ReportService;
import com.buffetttest.evaluation.report.ReportStore;
import com.buffetttest.evaluation.run.WeeklyRecovery;

/** Admin APIs for the Telegram admin chat (backend #50). Internal routes, not routed by the gateway (§44). */
class AdminOperationsControllerTest {

	private static final OffsetDateTime ISSUED = OffsetDateTime.parse("2026-12-21T00:00:00Z");
	private static final OffsetDateTime REVOKED = OffsetDateTime.parse("2026-12-21T03:00:00Z");

	private final ReportService service = mock(ReportService.class);
	private final ReportStore reports = mock(ReportStore.class);
	private final WeeklyStatus status = mock(WeeklyStatus.class);
	private final WeeklyRecovery recovery = mock(WeeklyRecovery.class);
	/** Saturday 2026-12-19 21:00 KST. */
	private static final java.time.Instant NOW = java.time.Instant.parse("2026-12-19T12:00:00Z");
	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(java.time.LocalDate.parse("2026-12-20"));
	private final AdminOperationsController controller = new AdminOperationsController(service, reports, status, recovery,
			java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));

	@Test
	void statusDefaultsToTheComingSundayAndAWeekWithoutABatchIsNotFound() {
		when(status.of(WINDOW)).thenReturn(Optional.of(Map.of("batchId", "2026-W51")));

		var response = controller.status(null);
		assertEquals(200, response.getStatusCode().value());
		assertEquals("2026-W51", response.getBody().get("batchId"));

		when(status.of(any())).thenReturn(Optional.empty());
		var missing = controller.status(java.time.LocalDate.parse("2026-12-27"));
		assertEquals(404, missing.getStatusCode().value());
		assertEquals(Map.of("error", "BATCH_NOT_FOUND"), missing.getBody());
	}

	@Test
	void aDateThatIsNotASundayIsABadRequest() {
		var saturday = java.time.LocalDate.parse("2026-12-19");
		var response = controller.badSunday(org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
				() -> controller.status(saturday)));
		assertEquals(400, response.getStatusCode().value());
		assertEquals(Map.of("error", "INVALID_SUNDAY"), response.getBody());
	}

	@Test
	void recoverAnswersAtOnceAndPassesOnARefusal() {
		when(recovery.start(WINDOW)).thenReturn(new WeeklyRecovery.Started("2026-W51", java.util.List.of("B"),
				java.util.List.of()));
		var started = controller.recover(null);
		assertEquals(202, started.getStatusCode().value());
		assertEquals(Map.of("batchId", "2026-W51", "retrying", java.util.List.of("B"), "waiting", java.util.List.of()),
				started.getBody());

		when(recovery.start(WINDOW)).thenReturn(new WeeklyRecovery.Refused(409, "ALREADY_DECIDED"));
		var refused = controller.recover(null);
		assertEquals(409, refused.getStatusCode().value());
		assertEquals(Map.of("error", "ALREADY_DECIDED"), refused.getBody());
	}

	@Test
	void revokingALiveReportEndsItsLinkWithTheReasonAndSaysWhichSelectionItBelongedTo() {
		when(service.revoke("RPT-1", "잘못된 근거")).thenReturn(true);
		when(reports.report("RPT-1")).thenReturn(Optional.of(
				new ReportStore.ReportRecord("RPT-1", "2026-W51", "SEL-1", ISSUED, REVOKED, "잘못된 근거")));

		var response = controller.revoke("RPT-1", Map.of("reason", "잘못된 근거"));

		assertEquals(200, response.getStatusCode().value());
		assertEquals(Map.of("reportId", "RPT-1", "selectionId", "SEL-1", "revokedAt", "2026-12-21T12:00:00+09:00"),
				response.getBody());
	}

	@Test
	void anUnknownOrAlreadyRevokedReportIsNotFound() {
		when(service.revoke(anyString(), anyString())).thenReturn(false);

		var response = controller.revoke("RPT-9", Map.of("reason", "중복"));

		assertEquals(404, response.getStatusCode().value());
		assertEquals(Map.of("error", "REPORT_NOT_FOUND"), response.getBody());
	}

	@Test
	void revokingNeedsAReason() {
		assertEquals(Map.of("error", "REASON_REQUIRED"), controller.revoke("RPT-1", Map.of("reason", " ")).getBody());
		assertEquals(400, controller.revoke("RPT-1", null).getStatusCode().value());
		assertEquals(400, controller.revoke("RPT-1", Map.of("reason", 3)).getStatusCode().value());
		verify(service, never()).revoke(any(), any());
	}
}
