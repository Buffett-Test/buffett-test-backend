package com.buffetttest.notification.alert;

import static com.buffetttest.notification.Examples.example;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import com.buffetttest.notification.Notice;
import com.buffetttest.notification.RequestRejected;

/** B04-01: the publication request is checked and posted as one plain-text message ending with the notice. */
/** Admin alerts: what the evaluation service may send and how each reads in the admin chat (decision record §30, §49). */
class AdminAlertsTest {

	@Test
	void anAdminAlertCarriesOnlyIdsReasonAndTimeWithTheNoticeAndNoLink() {
		AdminAlerts.Alert alert = AdminAlerts.Alert.parse(example("notification-admin-alert"));
		String text = AdminAlerts.text(alert);
		assertEquals("""
				[관리자 알림] PUBLICATION_HELD
				배치: 2026-W51
				선정 ID: SEL-2026W51-PARTIAL
				사유: NOT_PUBLISHABLE
				설명: Large 결과가 PARTIAL(비교 1·재검토 1·실패 1)이라 게시하지 않았습니다
				시각: 2026-12-21T09:00:00+09:00

				""" + Notice.TEXT, text);
	}

	@Test
	void theEvaluationServiceMaySendOnlyItsOwnKindsOfAlerts() {
		for (String kind : List.of("TELEGRAM_FAILED", "TELEGRAM_UNKNOWN", "OTHER")) {
			Map<String, Object> body = example("notification-admin-alert");
			body.put("kind", kind);
			assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(body), kind);
		}
		Map<String, Object> badReason = example("notification-admin-alert");
		badReason.put("reason", "SOMETHING");
		assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(badReason));
		Map<String, Object> noBatch = example("notification-admin-alert");
		noBatch.remove("batchId");
		assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(noBatch));
		Map<String, Object> deliveryFailed = example("notification-admin-alert");
		deliveryFailed.put("kind", "DELIVERY_FAILED");
		deliveryFailed.put("reason", null);
		assertEquals(AlertKind.DELIVERY_FAILED, AdminAlerts.Alert.parse(deliveryFailed).kind());
		Map<String, Object> partial = example("notification-admin-alert");
		partial.put("kind", "PUBLISHED_PARTIAL");
		partial.put("reason", null);
		assertEquals(AlertKind.PUBLISHED_PARTIAL, AdminAlerts.Alert.parse(partial).kind());
		Map<String, Object> heldWithoutReason = example("notification-admin-alert");
		heldWithoutReason.put("reason", null);
		assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(heldWithoutReason), "400, not 500");
		Map<String, Object> noTime = example("notification-admin-alert");
		noTime.remove("occurredAt");
		assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(noTime), "only RECOVERY_FINISHED and EVALUATION_FINISHED may omit it");
		Map<String, Object> published = example("notification-admin-alert");
		published.put("kind", "PUBLISHED");
		published.put("reason", null);
		assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(published), "PUBLISHED is raised here");
	}

	private static final java.time.Clock SUNDAY_NOON = java.time.Clock.fixed(
			java.time.Instant.parse("2026-12-20T03:00:00Z"), java.time.ZoneOffset.UTC);

	private static Map<String, Object> evaluationFailed(String stage) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("kind", "EVALUATION_FAILED");
		body.put("batchId", "2026-W51");
		body.put("selectionId", null);
		body.put("reason", stage);
		body.put("detail", "평가를 마친 기업이 없어 선정(Large)을 요청하지 않았습니다");
		body.put("occurredAt", "2026-12-20T12:00:00+09:00");
		body.put("sunday", "2026-12-20");
		body.put("decisionAt", "2026-12-21T09:00:00+09:00");
		return body;
	}

	@Test
	void anEvaluationFailureEndsWithTheRecoverCommandBeforeTheDecision() {
		String text = AdminAlerts.text(AdminAlerts.Alert.parse(evaluationFailed("SMALL"), SUNDAY_NOON));
		assertEquals("""
				[관리자 알림] EVALUATION_FAILED
				배치: 2026-W51
				사유: SMALL
				설명: 평가를 마친 기업이 없어 선정(Large)을 요청하지 않았습니다
				시각: 2026-12-20T12:00:00+09:00
				안내: /recover 2026-12-20 로 실패·미평가 기업을 다시 평가하고 다시 선정할 수 있습니다(게시 결정 2026-12-21 09:00 전까지)

				""" + Notice.TEXT, text);
		assertEquals("LARGE", AdminAlerts.Alert.parse(evaluationFailed("LARGE"), SUNDAY_NOON).reason());

		var afterDecision = java.time.Clock.offset(SUNDAY_NOON, java.time.Duration.ofDays(1));
		assertTrue(AdminAlerts.Alert.parse(evaluationFailed("LARGE"), afterDecision).hint()
				.startsWith("게시 결정 시각이 지나 이 주는 /recover 로 바꿀 수 없습니다. /status 2026-12-20"));

		for (Object stage : java.util.Arrays.asList(null, "PUBLISH", "small")) {
			Map<String, Object> body = evaluationFailed("SMALL");
			body.put("reason", stage);
			assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(body, SUNDAY_NOON), String.valueOf(stage));
		}
		Map<String, Object> noSunday = evaluationFailed("SMALL");
		noSunday.remove("sunday");
		assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(noSunday, SUNDAY_NOON));
	}

	/** The body of backend #57: no occurredAt, the selection's result and whether it was a manual run. */
	private static Map<String, Object> evaluationFinished(boolean manual, boolean publishable) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("kind", "EVALUATION_FINISHED");
		body.put("batchId", "2026-W51");
		body.put("selectionId", "SEL-2026W51-1");
		body.put("sunday", "2026-12-20");
		body.put("evaluated", 30);
		body.put("total", 30);
		body.put("batchResult", "SELECTED");
		body.put("publishable", publishable);
		body.put("decisionAt", "2026-12-21T09:00:00+09:00");
		body.put("manual", manual);
		return body;
	}

	@Test
	void anEvaluationFinishedAlertSaysWhatComesNextForAManualAndAScheduledRun() {
		AdminAlerts.Alert manual = AdminAlerts.Alert.parse(evaluationFinished(true, true), SUNDAY_NOON);
		assertEquals("""
				[관리자 알림] EVALUATION_FINISHED
				배치: 2026-W51
				선정 ID: SEL-2026W51-1
				설명: 평가를 마쳤습니다: 30곳 중 30곳, 선정 SELECTED, 게시 가능
				시각: 2026-12-20T12:00:00+09:00
				안내: /publish 2026-12-20 로 게시하세요

				""" + Notice.TEXT, AdminAlerts.text(manual));

		String scheduled = AdminAlerts.text(AdminAlerts.Alert.parse(evaluationFinished(false, true), SUNDAY_NOON));
		assertTrue(scheduled.contains("안내: 2026-12-21 09:00에 자동 게시합니다"), scheduled);
		assertFalse(scheduled.contains("/publish"), scheduled);

		String held = AdminAlerts.text(AdminAlerts.Alert.parse(evaluationFinished(true, false), SUNDAY_NOON));
		assertTrue(held.contains("게시 불가"), held);
		assertTrue(held.contains("보류(HELD)로 확정됩니다. /recover 2026-12-20 로 다시 돌릴 수 있습니다"), held);
		String heldScheduled = AdminAlerts.text(AdminAlerts.Alert.parse(evaluationFinished(false, false), SUNDAY_NOON));
		assertTrue(heldScheduled.contains("2026-12-21 09:00 자동 결정 때 보류(HELD)로 확정됩니다"), heldScheduled);
	}

	@Test
	void anEvaluationFinishedAlertWithoutItsFieldsIsABadRequest() {
		for (String field : List.of("evaluated", "total", "publishable", "sunday", "decisionAt", "manual")) {
			Map<String, Object> body = evaluationFinished(true, true);
			body.remove(field);
			assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(body, SUNDAY_NOON), field);
		}
		Map<String, Object> withReason = evaluationFinished(true, true);
		withReason.put("reason", "SMALL");
		assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(withReason, SUNDAY_NOON));
	}

	/** The body the admin recovery sends (backend #50): no occurredAt, its own fields, ALREADY_DECIDED when stopped. */
	private static Map<String, Object> recoveryFinished() {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("kind", "RECOVERY_FINISHED");
		body.put("batchId", "2026-W51");
		body.put("selectionId", "SEL-2026W51-RECOVERED");
		body.put("evaluated", 28);
		body.put("total", 30);
		body.put("selectionStatus", "COMPLETED");
		body.put("publishable", true);
		return body;
	}

	@Test
	void aRecoveryFinishedAlertIsAcceptedAsTheRecoverySendsIt() {
		AdminAlerts.Alert alert = AdminAlerts.Alert.parse(recoveryFinished(), SUNDAY_NOON);
		assertEquals(java.time.Instant.parse("2026-12-20T03:00:00Z"), alert.occurredAt().toInstant(),
				"the arrival time stands in for the missing occurredAt");
		assertEquals("""
				[관리자 알림] RECOVERY_FINISHED
				배치: 2026-W51
				선정 ID: SEL-2026W51-RECOVERED
				설명: 재선정을 마쳤습니다. 게시 가능: 예. 30곳 중 28곳 평가
				시각: 2026-12-20T12:00:00+09:00

				""" + Notice.TEXT, AdminAlerts.text(alert));

		Map<String, Object> decided = recoveryFinished();
		decided.put("reason", "ALREADY_DECIDED");
		decided.put("selectionId", null);
		decided.put("selectionStatus", "NOT_STARTED");
		decided.remove("publishable");
		String text = AdminAlerts.text(AdminAlerts.Alert.parse(decided, SUNDAY_NOON));
		assertTrue(text.contains("사유: ALREADY_DECIDED\n설명: 재평가 중 게시가 결정돼 다시 선정하지 않았습니다. 30곳 중 28곳 평가\n"),
				text);

		Map<String, Object> notRecorded = recoveryFinished();
		notRecorded.put("selectionStatus", "NOT_RECORDED");
		assertTrue(AdminAlerts.Alert.parse(notRecorded, SUNDAY_NOON).detail().startsWith("재선정 결과가 기록 기한 안에"));

		Map<String, Object> otherReason = recoveryFinished();
		otherReason.put("reason", "NOT_PUBLISHABLE");
		assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(otherReason, SUNDAY_NOON));
		Map<String, Object> noStatus = recoveryFinished();
		noStatus.remove("selectionStatus");
		assertThrows(RequestRejected.class, () -> AdminAlerts.Alert.parse(noStatus, SUNDAY_NOON));
	}
}
