package com.buffetttest.evaluation;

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

/**
 * Manual weekly run for the demo and submission period (decision record §43). The Sunday and Monday schedules stay;
 * both paths share the one claim per week and the one publication decision per batch, so nothing runs twice.
 * Internal admin routes: not routed by the Gateway.
 */
@RestController
class WeeklyAdminController {

	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	private final WeeklyEvaluationScheduler scheduler;
	private final WeeklyPublication publication;
	private final Clock clock;
	private final Executor background;

	@Autowired
	WeeklyAdminController(WeeklyEvaluationScheduler scheduler, WeeklyPublication publication) {
		this(scheduler, publication, Clock.systemUTC(), task -> Thread.ofVirtual().name("manual-weekly-evaluation").start(task));
	}

	WeeklyAdminController(WeeklyEvaluationScheduler scheduler, WeeklyPublication publication, Clock clock, Executor background) {
		this.scheduler = scheduler;
		this.publication = publication;
		this.clock = clock;
		this.background = background;
	}

	/** Screens and claims the week now, then runs Small and Large in the background. Progress is in the logs. */
	@PostMapping("/admin/weekly/evaluate")
	ResponseEntity<Map<String, Object>> evaluate(
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate sunday) {
		var window = window(sunday);
		var plan = scheduler.claimNow(window, clock.instant());
		if (plan.isEmpty()) {
			return ResponseEntity.status(409).body(Map.of("batchId", WeeklyScreeningPlanner.batchId(window),
					"message", "이미 실행한 주이거나 평가 대상이 없습니다"));
		}
		// Collected for a day from now, as the schedule collects from Sunday 09:00 to Monday 09:00 (decision record §45)
		Instant cutoff = clock.instant().plus(Duration.ofDays(1));
		background.execute(() -> scheduler.dispatch(plan.get(), cutoff));
		return ResponseEntity.accepted().body(Map.of("batchId", plan.get().batch().batchId(),
				"asOf", window.asOf().toString(), "priceDate", plan.get().priceDate().toString(),
				"companies", plan.get().companyIds().size()));
	}

	/** Decides and hands over the week's publication now. */
	@PostMapping("/admin/weekly/publish")
	ResponseEntity<Map<String, Object>> publish(
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate sunday) {
		var window = window(sunday);
		return publication.publishNow(window, clock.instant()).map(decision -> {
			Map<String, Object> body = new LinkedHashMap<>();
			body.put("batchId", decision.batchId());
			body.put("decision", decision.decision());
			body.put("selectionId", decision.selectionId());
			body.put("holdReason", decision.holdReason());
			body.put("delivered", decision.deliveredAt() != null);
			body.put("deliveryFailed", decision.deliveryFailedAt() != null);
			return ResponseEntity.ok(body);
		}).orElseGet(() -> ResponseEntity.status(404).body(Map.of("batchId", WeeklyScreeningPlanner.batchId(window),
				"message", "이 주의 평가 배치가 없습니다")));
	}

	/** The given Sunday, or the coming one (today if it is Sunday) in KST. */
	private WeeklyEvaluationWindow window(LocalDate sunday) {
		return new WeeklyEvaluationWindow(sunday != null ? sunday
				: LocalDate.ofInstant(clock.instant(), KST).with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)));
	}
}
