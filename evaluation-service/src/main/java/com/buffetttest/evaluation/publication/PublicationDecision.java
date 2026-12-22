package com.buffetttest.evaluation.publication;

import java.util.List;
import java.util.Optional;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SelectionAttempt;


/**
 * Why the selection current at Monday 09:00 is held (decision record §30 "보류 사유"), or nothing when it is published:
 * a result verified as publishable gets candidates with the report link, a verified normal zero a link-free notice.
 * <ul>
 * <li>{@code NO_RESULT_BY_CUTOFF}: no current selection, or none recorded by 09:00;</li>
 * <li>{@code NOT_VERIFIED}: recorded without the evaluation service's check;</li>
 * <li>{@code NOT_PUBLISHABLE}: failed, incomparable, with check issues, or partial with too few companies evaluated or
 * no candidate.</li>
 * </ul>
 */
final class PublicationDecision {

	private PublicationDecision() {}

	record Hold(String reason, List<String> issues, String detail) {
		Hold {
			issues = List.copyOf(issues);
		}
	}

	/** @param current the selection attempt current at the cutoff, if any */
	static Optional<Hold> hold(Optional<SelectionAttempt> current) {
		if (current.isEmpty() || !current.get().recordedByCutoff()) {
			return Optional.of(new Hold("NO_RESULT_BY_CUTOFF", List.of(),
					"월요일 09:00까지 저장된 현재 선정 결과가 없어 게시하지 않았습니다"));
		}
		SelectionAttempt attempt = current.get();
		if (!attempt.completed()) {
			return Optional.of(new Hold("NOT_PUBLISHABLE", List.of("Large 작업 실패"), "Large 작업이 실패해 게시하지 않았습니다"));
		}
		if (attempt.publishable() == null) {
			return Optional.of(new Hold("NOT_VERIFIED", List.of(), "검산 전에 저장된 결과라 게시하지 않았습니다"));
		}
		if (attempt.publishable() || Boolean.TRUE.equals(attempt.normalZeroCandidates())) {
			return Optional.empty();
		}
		List<String> issues = attempt.verificationIssues() == null ? List.of() : attempt.verificationIssues();
		return Optional.of(new Hold("NOT_PUBLISHABLE", issues, "Large 결과가 " + attempt.completion() + "·"
				+ attempt.batchResult() + "라 게시하지 않았습니다" + (issues.isEmpty() ? "" : "(검산 문제 " + issues.size() + "건)")));
	}
}
