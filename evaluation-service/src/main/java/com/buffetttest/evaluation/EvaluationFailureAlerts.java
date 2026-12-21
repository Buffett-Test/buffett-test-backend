package com.buffetttest.evaluation;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.buffetttest.evaluation.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.EvaluationBatch.SelectionEntry;

/**
 * {@code EVALUATION_FAILED} to the admin chat (decision record §49, backend #50): what the weekly run could not finish
 * after its own retries, so the admin can ask for a recovery before the publication decision. Raised only by the
 * weekly run ({@link WeeklyEvaluationScheduler#dispatch}); the admin recovery reports with RECOVERY_FINISHED instead.
 * Sent in the background: the alert never delays the run or changes what it records.
 */
@Component
class EvaluationFailureAlerts {

	private static final Logger log = LoggerFactory.getLogger(EvaluationFailureAlerts.class);
	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	/** Sends nothing; for a scheduler built without the notification service. */
	static final EvaluationFailureAlerts NONE = new EvaluationFailureAlerts(null, Clock.systemUTC(), task -> { });

	private final NotificationClient notification;
	private final Clock clock;
	private final Executor background;

	@Autowired
	EvaluationFailureAlerts(NotificationClient notification) {
		this(notification, Clock.systemUTC(), task -> Thread.ofVirtual().name("evaluation-failed-alert").start(task));
	}

	EvaluationFailureAlerts(NotificationClient notification, Clock clock, Executor background) {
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
		try {
			background.execute(() -> notification.alert(alert));
		} catch (RuntimeException ex) {
			log.error("EVALUATION_FAILED alert for {} was not started ({})", plan.batch().batchId(),
					ex.getClass().getSimpleName());
		}
	}

	private static String kst(Instant instant) {
		return instant.atZone(KST).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
	}
}
