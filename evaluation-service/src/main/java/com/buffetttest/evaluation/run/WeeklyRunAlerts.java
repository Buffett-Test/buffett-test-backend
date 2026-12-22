package com.buffetttest.evaluation.run;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.client.NotificationClient;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.batch.EvaluationBatch.SelectionEntry;


/**
 * What the weekly run tells the admin chat (decision record §49, backend #50 and #57), for the scheduled run and the
 * manual one ({@code /admin/weekly/evaluate}) alike:
 * <ul>
 * <li>{@code EVALUATION_FAILED}: what the run could not finish after its own retries, so the admin can ask for a
 * recovery before the publication decision.</li>
 * <li>{@code EVALUATION_FINISHED}: the last selection was recorded COMPLETED by the cutoff, with whether it can be
 * published, so a manual run need not be watched with {@code /status}.</li>
 * </ul>
 * Raised only by the weekly run ({@link WeeklyEvaluationScheduler#dispatch}); the admin recovery reports with
 * RECOVERY_FINISHED instead. Sent in the background, one after another in the order raised, so a run's
 * EVALUATION_FAILED comes before its EVALUATION_FINISHED: the alerts never delay the run or change what it records.
 */
@Component
class WeeklyRunAlerts {

	private static final Logger log = LoggerFactory.getLogger(WeeklyRunAlerts.class);
	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	/** Sends nothing; for a scheduler built without the notification service. */
	static final WeeklyRunAlerts NONE = new WeeklyRunAlerts(null, Clock.systemUTC(), task -> { });

	private final NotificationClient notification;
	private final Clock clock;
	private final Executor background;

	@Autowired
	WeeklyRunAlerts(NotificationClient notification) {
		this(notification, Clock.systemUTC(),
				Executors.newSingleThreadExecutor(Thread.ofVirtual().name("weekly-run-alert").factory()));
	}

	WeeklyRunAlerts(NotificationClient notification, Clock clock, Executor background) {
		this.notification = notification;
		this.clock = clock;
		this.background = background;
	}

	/** Small failures left after the retry: companies FAILED or not evaluated. Nothing when every company completed. */
	void smallEntries(WeeklyEvaluationPlan plan, String selectionId, List<SelectionEntry> entries, Instant decisionAt) {
		var counts = new EnumMap<RunStatus, Long>(RunStatus.class);
		entries.forEach(entry -> counts.merge(entry.runStatus(), 1L, Long::sum));
		long failed = counts.getOrDefault(RunStatus.FAILED, 0L);
		long notEvaluated = counts.getOrDefault(RunStatus.NOT_EVALUATED, 0L);
		if (failed + notEvaluated == 0) {
			return;
		}
		send(plan, "SMALL", selectionId, decisionAt, "재시도 뒤에도 " + entries.size() + "곳 중 실패 " + failed
				+ "곳, 미평가 " + notEvaluated + "곳이 남아 이 상태로 선정을 요청했습니다");
	}

	void noSmallResult(WeeklyEvaluationPlan plan, Instant decisionAt) {
		send(plan, "SMALL", null, decisionAt, "평가를 마친 기업이 없어 선정(Large)을 요청하지 않았습니다");
	}

	void noSnapshots(WeeklyEvaluationPlan plan, Instant decisionAt) {
		send(plan, "SMALL", null, decisionAt, "선정한 기업의 스냅숏을 하나도 만들지 못해 평가를 시작하지 못했습니다");
	}

	/** The last selection of the run FAILED, after the one automatic request again. */
	void largeFailed(WeeklyEvaluationPlan plan, String selectionId, Map<String, Object> error, Instant decisionAt) {
		Object code = error == null ? null : error.get("code");
		send(plan, "LARGE", selectionId, decisionAt,
				"선정(Large)이 실패했습니다" + (code == null ? "" : "(" + code + ")"));
	}

	void largeNotRecorded(WeeklyEvaluationPlan plan, String selectionId, Instant decisionAt) {
		send(plan, "LARGE", selectionId, decisionAt, "선정(Large) 결과가 기록 기한 안에 오지 않았습니다");
	}

	/** The run stopped on an exception; the stage is the one it was in. */
	void stopped(WeeklyEvaluationPlan plan, String stage, String selectionId, RuntimeException ex, Instant decisionAt) {
		send(plan, stage, selectionId, decisionAt, "평가가 중간에 멈췄습니다(" + ex.getClass().getSimpleName() + ")");
	}

	/**
	 * EVALUATION_FINISHED: the run's last selection was recorded COMPLETED by its cutoff. {@code manual} tells the
	 * admin to publish with {@code /publish}; a scheduled run is decided by itself at the cutoff.
	 */
	void finished(WeeklyEvaluationPlan plan, String selectionId, List<SelectionEntry> entries, String batchResult,
			boolean publishable, Instant decisionAt, boolean manual) {
		if (notification == null) {
			return;
		}
		Map<String, Object> alert = new LinkedHashMap<>();
		alert.put("kind", "EVALUATION_FINISHED");
		alert.put("batchId", plan.batch().batchId());
		alert.put("selectionId", selectionId);
		alert.put("sunday", plan.window().evaluationSunday().toString());
		alert.put("evaluated", (int) entries.stream().filter(entry -> entry.runStatus() == RunStatus.COMPLETED).count());
		alert.put("total", entries.size());
		alert.put("batchResult", batchResult);
		alert.put("publishable", publishable);
		alert.put("decisionAt", kst(decisionAt));
		alert.put("manual", manual);
		alert.put("occurredAt", kst(clock.instant()));
		hand(plan, alert);
	}

	private void send(WeeklyEvaluationPlan plan, String stage, String selectionId, Instant decisionAt, String detail) {
		if (notification == null) {
			return;
		}
		Map<String, Object> alert = new LinkedHashMap<>();
		alert.put("kind", "EVALUATION_FAILED");
		alert.put("batchId", plan.batch().batchId());
		alert.put("selectionId", selectionId);
		alert.put("reason", stage);
		alert.put("detail", detail);
		alert.put("occurredAt", kst(clock.instant()));
		alert.put("sunday", plan.window().evaluationSunday().toString());
		alert.put("decisionAt", kst(decisionAt));
		hand(plan, alert);
	}

	private void hand(WeeklyEvaluationPlan plan, Map<String, Object> alert) {
		try {
			background.execute(() -> notification.alert(alert));
		} catch (RuntimeException ex) {
			log.error("{} alert for {} was not started ({})", alert.get("kind"), plan.batch().batchId(),
					ex.getClass().getSimpleName());
		}
	}

	private static String kst(Instant instant) {
		return instant.atZone(KST).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
	}
}
