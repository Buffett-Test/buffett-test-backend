package com.buffetttest.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** B04-01: the publication request is checked and posted as one plain-text message ending with the notice. */
class PublicationMessageTest {

	static final JsonMapper JSON = JsonMapper.builder().build();

	static Map<String, Object> example(String name) {
		try (InputStream in = PublicationMessageTest.class.getResourceAsStream("/examples/" + name + ".json")) {
			return JSON.readValue(in, new TypeReference<Map<String, Object>>() {});
		} catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	@Test
	void theCandidateExampleIsPostedAsTheArchitectureExampleShowsIt() {
		Publication publication = Publication.parse(example("notification-publish-request"));
		assertEquals("""
				이번 주 관찰 후보 (2026-12-19 기준)

				1. 삼성전자
				두 부문의 영업흑자가 관찰 근거이며, 최근 귀속 이익 둔화가 이어지는지 확인할 필요가 있다.
				· 시가총액 420조원, FY2025 귀속 순이익 35조원 (2026-12-18 시가총액·FY2025 귀속 순이익 / 원)
				· 부문 가 영업이익 20조원, 부문 나 영업이익 10조원 (2026Q3 누적 / 원)

				리포트: https://example.invalid/r/Zk3m9QxT7vB2nLwD4sHc8aPeR1uYfJ6g

				""" + PublicationMessage.NOTICE, PublicationMessage.text(publication));
	}

	@Test
	void aNormalZeroWeekHasNoLinkAndOnlyTheNotice() {
		String text = PublicationMessage.text(Publication.parse(example("notification-publish-no-candidates")));
		assertEquals("이번 주 신규 관찰 후보 없음 (2026-12-19 기준)\n\n" + PublicationMessage.NOTICE, text);
		assertFalse(text.contains("http"));
	}

	@Test
	void theAsOfDateIsTheKstDate() {
		Map<String, Object> body = example("notification-publish-no-candidates");
		body.put("asOf", "2026-12-19T00:30:00Z");
		assertTrue(PublicationMessage.text(Publication.parse(body)).startsWith("이번 주 신규 관찰 후보 없음 (2026-12-19 기준)"));
	}

	@Test
	void aLongMessageShortensTheEvidenceExcerptsToFitOneMessage() {
		Map<String, Object> body = example("notification-publish-request");
		List<Object> candidates = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			Map<String, Object> candidate = new LinkedHashMap<>(castMap(((List<?>) body.get("candidates")).get(0)));
			candidate.put("companyId", "00593" + i);
			candidate.put("keyEvidence", List.of(evidence("E01", "가".repeat(1500)), evidence("E02", "나".repeat(1500))));
			candidates.add(candidate);
		}
		body.put("candidates", candidates);

		String text = PublicationMessage.text(Publication.parse(body));

		assertTrue(text.length() <= PublicationMessage.MAX_LENGTH, String.valueOf(text.length()));
		assertTrue(text.contains("…"), text);
		assertTrue(text.endsWith(PublicationMessage.NOTICE));
		assertTrue(text.contains("리포트: https://example.invalid/r/"));
		assertEquals(3, text.split("두 부문의 영업흑자", -1).length - 1);
	}

	@Test
	void aMessageThatCannotFitEvenWithoutExcerptsIsInvalid() {
		Map<String, Object> body = example("notification-publish-request");
		Map<String, Object> candidate = castMap(((List<?>) body.get("candidates")).get(0));
		candidate.put("summary", "가".repeat(5000));
		Publication publication = Publication.parse(body);
		PublicationRejected rejected = assertThrows(PublicationRejected.class, () -> PublicationMessage.text(publication));
		assertEquals("INVALID_PUBLICATION", rejected.code());
	}

	// --- request check (400 INVALID_PUBLICATION) ---

	@Test
	void theKindMustMatchTheCandidatesAndTheLink() {
		List<Map<String, Object>> invalid = new ArrayList<>();
		Map<String, Object> noLink = example("notification-publish-request");
		noLink.put("reportUrl", null);
		invalid.add(noLink);
		Map<String, Object> noCandidates = example("notification-publish-request");
		noCandidates.put("candidates", List.of());
		invalid.add(noCandidates);
		Map<String, Object> zeroWithLink = example("notification-publish-no-candidates");
		zeroWithLink.put("reportUrl", "https://example.invalid/r/x");
		invalid.add(zeroWithLink);
		Map<String, Object> zeroWithCandidate = example("notification-publish-no-candidates");
		zeroWithCandidate.put("candidates", example("notification-publish-request").get("candidates"));
		invalid.add(zeroWithCandidate);
		Map<String, Object> fourCandidates = example("notification-publish-request");
		Object one = ((List<?>) fourCandidates.get("candidates")).get(0);
		fourCandidates.put("candidates", List.of(one, one, one, one));
		invalid.add(fourCandidates);
		Map<String, Object> unknownKind = example("notification-publish-request");
		unknownKind.put("kind", "PARTIAL");
		invalid.add(unknownKind);
		Map<String, Object> noSelection = example("notification-publish-request");
		noSelection.put("selectionId", " ");
		invalid.add(noSelection);
		Map<String, Object> badAsOf = example("notification-publish-request");
		badAsOf.put("asOf", "2026-12-19");
		invalid.add(badAsOf);
		Map<String, Object> threeEvidence = example("notification-publish-request");
		Map<String, Object> candidate = castMap(((List<?>) threeEvidence.get("candidates")).get(0));
		candidate.put("keyEvidence", List.of(evidence("E1", "a"), evidence("E2", "b"), evidence("E3", "c")));
		invalid.add(threeEvidence);
		Map<String, Object> noName = example("notification-publish-request");
		castMap(((List<?>) noName.get("candidates")).get(0)).remove("name");
		invalid.add(noName);
		Map<String, Object> notHttp = example("notification-publish-request");
		notHttp.put("reportUrl", "javascript:alert(1)");
		invalid.add(notHttp);

		for (Map<String, Object> body : invalid) {
			PublicationRejected rejected = assertThrows(PublicationRejected.class, () -> Publication.parse(body),
					body.toString());
			assertEquals("INVALID_PUBLICATION", rejected.code());
			assertEquals(400, rejected.status());
		}
		assertThrows(PublicationRejected.class, () -> Publication.parse(null));
	}

	@Test
	void theExamplesAreValid() {
		Publication candidates = Publication.parse(example("notification-publish-request"));
		assertEquals("SEL-2026W51-FULL", candidates.selectionId());
		assertEquals(Publication.Kind.CANDIDATES, candidates.kind());
		Publication zero = Publication.parse(example("notification-publish-no-candidates"));
		assertNull(zero.reportUrl());
		assertTrue(zero.candidates().isEmpty());
	}

	// --- admin alerts ---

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

				""" + PublicationMessage.NOTICE, text);
	}

	@Test
	void theEvaluationServiceMaySendOnlyItsOwnKindsOfAlerts() {
		for (String kind : List.of("TELEGRAM_FAILED", "TELEGRAM_UNKNOWN", "OTHER")) {
			Map<String, Object> body = example("notification-admin-alert");
			body.put("kind", kind);
			assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(body), kind);
		}
		Map<String, Object> badReason = example("notification-admin-alert");
		badReason.put("reason", "SOMETHING");
		assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(badReason));
		Map<String, Object> noBatch = example("notification-admin-alert");
		noBatch.remove("batchId");
		assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(noBatch));
		Map<String, Object> deliveryFailed = example("notification-admin-alert");
		deliveryFailed.put("kind", "DELIVERY_FAILED");
		deliveryFailed.put("reason", null);
		assertEquals("DELIVERY_FAILED", AdminAlerts.Alert.parse(deliveryFailed).kind());
		Map<String, Object> partial = example("notification-admin-alert");
		partial.put("kind", "PUBLISHED_PARTIAL");
		partial.put("reason", null);
		assertEquals("PUBLISHED_PARTIAL", AdminAlerts.Alert.parse(partial).kind());
		Map<String, Object> heldWithoutReason = example("notification-admin-alert");
		heldWithoutReason.put("reason", null);
		assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(heldWithoutReason), "400, not 500");
		Map<String, Object> noTime = example("notification-admin-alert");
		noTime.remove("occurredAt");
		assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(noTime), "only RECOVERY_FINISHED and EVALUATION_FINISHED may omit it");
		Map<String, Object> published = example("notification-admin-alert");
		published.put("kind", "PUBLISHED");
		published.put("reason", null);
		assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(published), "PUBLISHED is raised here");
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

				""" + PublicationMessage.NOTICE, text);
		assertEquals("LARGE", AdminAlerts.Alert.parse(evaluationFailed("LARGE"), SUNDAY_NOON).reason());

		var afterDecision = java.time.Clock.offset(SUNDAY_NOON, java.time.Duration.ofDays(1));
		assertTrue(AdminAlerts.Alert.parse(evaluationFailed("LARGE"), afterDecision).hint()
				.startsWith("게시 결정 시각이 지나 이 주는 /recover 로 바꿀 수 없습니다. /status 2026-12-20"));

		for (Object stage : java.util.Arrays.asList(null, "PUBLISH", "small")) {
			Map<String, Object> body = evaluationFailed("SMALL");
			body.put("reason", stage);
			assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(body, SUNDAY_NOON), String.valueOf(stage));
		}
		Map<String, Object> noSunday = evaluationFailed("SMALL");
		noSunday.remove("sunday");
		assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(noSunday, SUNDAY_NOON));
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

				""" + PublicationMessage.NOTICE, AdminAlerts.text(manual));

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
			assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(body, SUNDAY_NOON), field);
		}
		Map<String, Object> withReason = evaluationFinished(true, true);
		withReason.put("reason", "SMALL");
		assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(withReason, SUNDAY_NOON));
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

				""" + PublicationMessage.NOTICE, AdminAlerts.text(alert));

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
		assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(otherReason, SUNDAY_NOON));
		Map<String, Object> noStatus = recoveryFinished();
		noStatus.remove("selectionStatus");
		assertThrows(PublicationRejected.class, () -> AdminAlerts.Alert.parse(noStatus, SUNDAY_NOON));
	}

	static Map<String, Object> evidence(String id, String excerpt) {
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("id", id);
		row.put("excerpt", excerpt);
		row.put("periodUnit", "FY2025 / 원");
		return row;
	}

	@SuppressWarnings("unchecked")
	static Map<String, Object> castMap(Object value) {
		return (Map<String, Object>) value;
	}
}
