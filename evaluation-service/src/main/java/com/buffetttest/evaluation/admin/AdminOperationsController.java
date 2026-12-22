package com.buffetttest.evaluation.admin;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.report.ReportService;
import com.buffetttest.evaluation.report.ReportStore;
import com.buffetttest.evaluation.run.WeeklyRecovery;

/**
 * Admin APIs the Telegram admin chat calls (backend #50): week status, recovery and report revocation. Internal
 * routes, not routed by the gateway (decision record §44). Errors are {@code {"error": code}}. No report link or token
 * appears in any answer.
 */
@RestController
class AdminOperationsController {

	private final ReportService service;
	private final ReportStore reports;
	private final WeeklyStatus status;
	private final WeeklyRecovery recovery;
	private final Clock clock;

	@Autowired
	AdminOperationsController(ReportService service, ReportStore reports, WeeklyStatus status, WeeklyRecovery recovery) {
		this(service, reports, status, recovery, Clock.systemUTC());
	}

	AdminOperationsController(ReportService service, ReportStore reports, WeeklyStatus status, WeeklyRecovery recovery,
			Clock clock) {
		this.service = service;
		this.reports = reports;
		this.status = status;
		this.recovery = recovery;
		this.clock = clock;
	}

	@GetMapping("/admin/weekly/status")
	ResponseEntity<Map<String, Object>> status(
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate sunday) {
		return status.of(window(sunday)).map(ResponseEntity::ok).orElseGet(() -> error(404, "BATCH_NOT_FOUND"));
	}

	/** Answers at once; the run goes on in the background and ends with the RECOVERY_FINISHED admin alert. */
	@PostMapping("/admin/weekly/recover")
	ResponseEntity<Map<String, Object>> recover(
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate sunday) {
		return switch (recovery.start(window(sunday))) {
			case WeeklyRecovery.Started started -> ResponseEntity.accepted().body(Map.of("batchId", started.batchId(),
					"retrying", started.retrying(), "waiting", started.waiting()));
			case WeeklyRecovery.Refused refused -> error(refused.status(), refused.error());
		};
	}

	/** Ends one report link for good, with the reason. Unknown and already revoked reports are both not found. */
	@PostMapping("/admin/reports/{reportId}/revoke")
	ResponseEntity<Map<String, Object>> revoke(@PathVariable String reportId,
			@RequestBody(required = false) Map<String, Object> body) {
		if (body == null || !(body.get("reason") instanceof String reason) || reason.isBlank()) {
			return error(400, "REASON_REQUIRED");
		}
		if (!service.revoke(reportId, reason.strip())) {
			return error(404, "REPORT_NOT_FOUND");
		}
		var revoked = reports.report(reportId).orElseThrow();
		return ResponseEntity.ok(Map.of("reportId", revoked.reportId(), "selectionId", revoked.selectionId(),
				"revokedAt", ReportStore.kst(revoked.revokedAt())));
	}

	/** The given Sunday, or the coming one (today if it is Sunday) in KST, as for the manual run. */
	private WeeklyEvaluationWindow window(LocalDate sunday) {
		return new WeeklyEvaluationWindow(sunday != null ? sunday
				: LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Seoul")).with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)));
	}

	/** {@code sunday} that is not a Sunday: the only argument these routes check by exception. */
	@org.springframework.web.bind.annotation.ExceptionHandler(IllegalArgumentException.class)
	ResponseEntity<Map<String, Object>> badSunday(IllegalArgumentException ex) {
		return error(400, "INVALID_SUNDAY");
	}

	static ResponseEntity<Map<String, Object>> error(int status, String code) {
		return ResponseEntity.status(status).body(Map.of("error", code));
	}
}
