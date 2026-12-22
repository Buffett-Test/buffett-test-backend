package com.buffetttest.evaluation.admin;

import java.time.Clock;
import java.time.Instant;
import java.time.Duration;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.publication.WeeklyPublication;
import com.buffetttest.evaluation.run.BatchRuns;
import com.buffetttest.evaluation.run.WeeklyEvaluationScheduler;

/**
 * Manual weekly run for the demo and submission period (decision record §43). The Sunday and Monday schedules stay;
 * both paths share the one claim per week and the one publication decision per batch, so nothing runs twice.
 * Internal admin routes: not routed by the Gateway. The admin chat calls them with {@code /evaluate} and
 * {@code /publish} (backend #57); errors are {@code {"error": code}} like the other admin routes.
 */
@RestController
class WeeklyAdminController {

	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	private final WeeklyEvaluationScheduler scheduler;
	private final WeeklyPublication publication;
	private final BatchRuns runs;
	private final Clock clock;
	private final Executor background;

	@Autowired
	WeeklyAdminController(WeeklyEvaluationScheduler scheduler, WeeklyPublication publication, BatchRuns runs) {
		this(scheduler, publication, runs, Clock.systemUTC(),
				task -> Thread.ofVirtual().name("manual-weekly-evaluation").start(task));
	}

	WeeklyAdminController(WeeklyEvaluationScheduler scheduler, WeeklyPublication publication, BatchRuns runs, Clock clock,
			Executor background) {
		this.scheduler = scheduler;
		this.publication = publication;
		this.runs = runs;
		this.clock = clock;
		this.background = background;
	}

	/** Screens and claims the week now, then runs Small and Large in the background. Progress is in the logs. */
	@PostMapping("/admin/weekly/evaluate")
	ResponseEntity<Map<String, Object>> evaluate(
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate sunday) {
		if (notSunday(sunday)) {
			return AdminOperationsController.error(400, "INVALID_SUNDAY");
		}
		var window = window(sunday);
		var plan = scheduler.claimNow(window, clock.instant());
		if (plan.isEmpty()) {
			// A staged plan that cannot be claimed was run already; without one, screening found nothing to run.
			return AdminOperationsController.error(409, scheduler.planned(window) ? "ALREADY_CLAIMED" : "NO_TARGETS");
		}
		// Collected for a day from now, as the schedule collects from Sunday 09:00 to Monday 09:00 (decision record §45)
		Instant cutoff = clock.instant().plus(Duration.ofDays(1));
		background.execute(() -> scheduler.dispatch(plan.get(), cutoff, true));
		return ResponseEntity.accepted().body(Map.of("batchId", plan.get().batch().batchId(),
				"asOf", window.asOf().toString(), "priceDate", plan.get().priceDate().toString(),
				"companies", plan.get().companyIds().size()));
	}

	/**
	 * Decides and hands over the week's publication now. Refused while the week's evaluation or a recovery runs: the
	 * decision is made once per batch, and made now it would hold a selection that is not finished yet.
	 */
	@PostMapping("/admin/weekly/publish")
	ResponseEntity<Map<String, Object>> publish(
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate sunday) {
		if (notSunday(sunday)) {
			return AdminOperationsController.error(400, "INVALID_SUNDAY");
		}
		var window = window(sunday);
		if (runs.running(window.batchId()).isPresent()) {
			return AdminOperationsController.error(409, "EVALUATION_RUNNING");
		}
		return publication.publishNow(window, clock.instant()).map(decision -> {
			Map<String, Object> body = new LinkedHashMap<>();
			body.put("batchId", decision.batchId());
			body.put("decision", decision.decision());
			body.put("selectionId", decision.selectionId());
			body.put("holdReason", decision.holdReason());
			body.put("delivered", decision.deliveredAt() != null);
			body.put("deliveryFailed", decision.deliveryFailedAt() != null);
			return ResponseEntity.ok(body);
		}).orElseGet(() -> AdminOperationsController.error(404, "BATCH_NOT_FOUND"));
	}

	private static boolean notSunday(LocalDate sunday) {
		return sunday != null && sunday.getDayOfWeek() != DayOfWeek.SUNDAY;
	}

	/** The given Sunday, or the coming one (today if it is Sunday) in KST. */
	private WeeklyEvaluationWindow window(LocalDate sunday) {
		return new WeeklyEvaluationWindow(sunday != null ? sunday
				: LocalDate.ofInstant(clock.instant(), KST).with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)));
	}
}
