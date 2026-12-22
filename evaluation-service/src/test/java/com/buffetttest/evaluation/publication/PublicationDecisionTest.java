package com.buffetttest.evaluation.publication;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SelectionAttempt;


/** B04-03·B04-04: which current result at Monday 09:00 is published, announced or held, and why. */
class PublicationDecisionTest {

	private static final OffsetDateTime AT = OffsetDateTime.parse("2026-12-20T13:00:00+09:00");

	@Test
	void publishableAndNormalZeroResultsAreNotHeld() {
		assertTrue(PublicationDecision.hold(Optional.of(attempt("COMPLETED", true, "FULL", "SELECTED", true, false, List.of())))
				.isEmpty());
		assertTrue(PublicationDecision.hold(Optional.of(attempt("COMPLETED", true, "FULL", "NO_CANDIDATES_AMONG_COMPARED",
				false, true, List.of()))).isEmpty());
	}

	@Test
	void noCurrentResultByTheCutoffIsHeldForThatReason() {
		assertEquals("NO_RESULT_BY_CUTOFF", PublicationDecision.hold(Optional.empty()).orElseThrow().reason());
		assertEquals("NO_RESULT_BY_CUTOFF", PublicationDecision.hold(Optional.of(
				attempt("COMPLETED", false, "FULL", "SELECTED", true, false, List.of()))).orElseThrow().reason());
		assertEquals("NO_RESULT_BY_CUTOFF", PublicationDecision.hold(Optional.of(
				attempt(null, false, null, null, null, null, null))).orElseThrow().reason());
	}

	@Test
	void aResultWithoutTheCheckIsNotVerified() {
		assertEquals("NOT_VERIFIED", PublicationDecision.hold(Optional.of(
				attempt("COMPLETED", true, "FULL", "SELECTED", null, null, null))).orElseThrow().reason());
	}

	@Test
	void partialFailedIncomparableAndCheckedOutResultsAreNotPublishable() {
		PublicationDecision.Hold partial = PublicationDecision.hold(Optional.of(
				attempt("COMPLETED", true, "PARTIAL", "SELECTED", false, false, List.of()))).orElseThrow();
		assertEquals("NOT_PUBLISHABLE", partial.reason());
		assertEquals("Large 결과가 PARTIAL·SELECTED라 게시하지 않았습니다", partial.detail());

		PublicationDecision.Hold checked = PublicationDecision.hold(Optional.of(attempt("COMPLETED", true, "FULL", "SELECTED",
				false, false, List.of("후보 A가 인용한 [A/E09]가 검증된 문서에 없음")))).orElseThrow();
		assertEquals(List.of("후보 A가 인용한 [A/E09]가 검증된 문서에 없음"), checked.issues());
		assertEquals("Large 결과가 FULL·SELECTED라 게시하지 않았습니다(검산 문제 1건)", checked.detail());

		assertEquals("NOT_PUBLISHABLE", PublicationDecision.hold(Optional.of(
				attempt("COMPLETED", true, "FULL", "NO_COMPARABLE", false, false, List.of()))).orElseThrow().reason());
		PublicationDecision.Hold failed = PublicationDecision.hold(Optional.of(
				attempt("FAILED", true, null, null, null, null, null))).orElseThrow();
		assertEquals("NOT_PUBLISHABLE", failed.reason());
		assertEquals("Large 작업이 실패해 게시하지 않았습니다", failed.detail());
	}

	private static SelectionAttempt attempt(String status, boolean recordedByCutoff, String completion, String batchResult,
			Boolean publishable, Boolean normalZero, List<String> issues) {
		return new SelectionAttempt("SEL-1", "JOB-1", AT, status, status == null ? null : AT, true, true, recordedByCutoff,
				completion, batchResult, null, publishable, normalZero, issues);
	}
}
