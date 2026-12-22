package com.buffetttest.evaluation.verification;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Splits a Large result into its batch-level outcome and one final outcome per selection entry (EvaluationEngine
 * API §3): compared companies from {@code verdicts}, the rest from {@code notCompared}. The per-company split is
 * stored only when the result names every entry exactly once with the entry's own evaluation; otherwise the reason is
 * kept as an issue and no company outcome is written. Recomputing the counts and publication flags is a separate check.
 */
public final class SelectionOutcomes {

	static final Set<String> COMPLETIONS = Set.of("FULL", "PARTIAL", "INVALID");
	static final Set<String> BATCH_RESULTS = Set.of("SELECTED", "NO_CANDIDATES_AMONG_COMPARED", "NO_COMPARABLE", "INVALID_INPUT");
	static final Set<String> VERDICTS = Set.of("CANDIDATE", "NOT_APPLICABLE");
	static final Set<String> NOT_COMPARED = Set.of("DATA_INSUFFICIENT", "JUDGMENT_DEFERRED", "MINIMUM_CONDITION_FAILED",
			"FAILED", "NOT_EVALUATED", "REVIEW_REQUIRED");

	private SelectionOutcomes() {}

	public record Entry(String companyId, String evaluationId) {}

	public record Outcome(String outcome, String reason) {}

	public record Split(String completion, String batchResult, String issue, Map<String, Outcome> outcomes) {}

	public static Split split(Map<String, Object> result, List<Entry> entries) {
		String completion = enumValue(result.get("completion"), COMPLETIONS);
		String batchResult = enumValue(result.get("batchResult"), BATCH_RESULTS);
		Map<String, String> expected = new LinkedHashMap<>();
		entries.forEach(entry -> expected.put(entry.companyId(), entry.evaluationId()));
		Map<String, Outcome> outcomes = new LinkedHashMap<>();
		if ("INVALID".equals(completion) && "INVALID_INPUT".equals(batchResult)
				&& result.get("verdicts") instanceof List<?> verdicts && verdicts.isEmpty()
				&& result.get("notCompared") instanceof List<?> notCompared && notCompared.isEmpty()) {
			// An invalid batch has no company list (EvaluationEngine API §3); no entry gets an outcome.
			return new Split(completion, batchResult, null, Map.of());
		}
		String issue = collect(result.get("verdicts"), "verdicts", "verdict", VERDICTS, false, expected, outcomes);
		if (issue == null) {
			issue = collect(result.get("notCompared"), "notCompared", "status", NOT_COMPARED, true, expected, outcomes);
		}
		if (issue == null && outcomes.size() != expected.size()) {
			issue = "Large 결과에 없는 기업이 있음";
		}
		if (issue == null && (completion == null || batchResult == null)) {
			issue = "completion 또는 batchResult가 계약 값이 아님";
		}
		return new Split(completion, batchResult, issue, issue == null ? Map.copyOf(outcomes) : Map.of());
	}

	private static String collect(Object value, String field, String outcomeField, Set<String> allowed,
			boolean evaluationMayBeNull, Map<String, String> expected, Map<String, Outcome> outcomes) {
		if (!(value instanceof List<?> items)) {
			return field + "가 목록이 아님";
		}
		for (Object item : items) {
			if (!(item instanceof Map<?, ?> row) || !(row.get("companyId") instanceof String companyId)) {
				return field + " 항목에 기업 ID가 없음";
			}
			if (!expected.containsKey(companyId)) {
				return field + "에 선정 요청에 없는 기업 " + companyId;
			}
			if (outcomes.containsKey(companyId)) {
				return "기업 " + companyId + "가 Large 결과에 두 번 이상 나옴";
			}
			Object evaluationId = row.get("evaluationId");
			boolean sameEvaluation = Objects.equals(evaluationId, expected.get(companyId))
					|| (evaluationMayBeNull && evaluationId == null);
			if (!sameEvaluation || (!evaluationMayBeNull && evaluationId == null)) {
				return "기업 " + companyId + "의 평가 ID가 선정 요청과 다름";
			}
			String outcome = enumValue(row.get(outcomeField), allowed);
			if (outcome == null) {
				return "기업 " + companyId + "의 " + field + "." + outcomeField + " 값이 계약 값이 아님";
			}
			outcomes.put(companyId, new Outcome(outcome, row.get("reason") instanceof String reason ? reason : null));
		}
		return null;
	}

	public static String enumValue(Object value, Set<String> allowed) {
		return value instanceof String text && allowed.contains(text) ? text : null;
	}
}
