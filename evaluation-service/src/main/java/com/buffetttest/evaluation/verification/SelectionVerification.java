package com.buffetttest.evaluation.verification;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verifies a completed Large result against the selection request that produced it (EvaluationEngine API §3·§4,
 * evaluation contract v2 §5, decision record §27) and recomputes the two publication flags:
 * <ul>
 * <li>every company's outcome is one its request entry allows, the counts match those outcomes, there are 0~3
 * candidates and they are exactly the {@code CANDIDATE} verdicts, and completion and batch result follow from the
 * counts;</li>
 * <li>the worker's own flags equal the flags recomputed from the counts (the worker calls only a FULL batch
 * publishable; the service also publishes one with at least {@link #MIN_EVALUATED_PERCENT}% of its companies
 * evaluated);</li>
 * <li>for a publishable result, each evidence ID a candidate's selection reason or price basis cites exists in that
 * company's verified document with snapshot references, and each metric of the candidate backed by its cited
 * evidence matches the candidate's pinned snapshot ({@link MetricCheck}).</li>
 * </ul>
 * Any issue makes both flags false. The issues are kept with the result as the reason.
 */
public final class SelectionVerification {

	/** Citation format of Large text, {@code [companyId/E01]}. */
	private static final Pattern CITATION = Pattern.compile("\\[([^\\[\\]/\\s]+)/(E[0-9]+)\\]");
	private static final List<String> COUNT_KEYS = List.of("total", "compared", "selected", "dataInsufficient",
			"judgmentDeferred", "minimumConditionFailed", "failed", "notEvaluated", "reviewRequired");
	private static final Map<String, String> STATUS_COUNTS = Map.of("DATA_INSUFFICIENT", "dataInsufficient",
			"JUDGMENT_DEFERRED", "judgmentDeferred", "MINIMUM_CONDITION_FAILED", "minimumConditionFailed",
			"FAILED", "failed", "NOT_EVALUATED", "notEvaluated", "REVIEW_REQUIRED", "reviewRequired");

	/** Share of the batch that must be evaluated (not failed, unevaluated or in review) to publish its candidates. */
	static final int MIN_EVALUATED_PERCENT = 90;

	private SelectionVerification() {}

	public record Verification(boolean publishable, boolean normalZeroCandidates, List<String> issues) {
		public Verification {
			issues = List.copyOf(issues);
			if (!issues.isEmpty() && (publishable || normalZeroCandidates)) {
				throw new IllegalArgumentException("A result with issues is neither publishable nor a normal zero");
			}
		}
	}

	/**
	 * @param request the selection request as sent and stored
	 * @param result the completed Large result
	 * @param snapshots the pinned snapshot by snapshot ID; may throw when the snapshot cannot be read
	 */
	public static Verification verify(Map<?, ?> request, Map<?, ?> result, Function<String, Map<String, Object>> snapshots) {
		List<String> issues = new ArrayList<>();
		Map<String, Map<?, ?>> entries = entries(request);
		String completion = SelectionOutcomes.enumValue(result.get("completion"), SelectionOutcomes.COMPLETIONS);
		String batchResult = SelectionOutcomes.enumValue(result.get("batchResult"), SelectionOutcomes.BATCH_RESULTS);
		boolean strict = request.get("meta") instanceof Map<?, ?> meta && "STRICT".equals(meta.get("timeMode"));

		if ("INVALID".equals(completion) || "INVALID_INPUT".equals(batchResult)) {
			if (!"INVALID".equals(completion) || !"INVALID_INPUT".equals(batchResult) || !empty(result.get("candidates"))
					|| !empty(result.get("verdicts")) || !empty(result.get("notCompared"))
					|| !Boolean.FALSE.equals(result.get("publishable"))
					|| !Boolean.FALSE.equals(result.get("normalZeroCandidates"))) {
				issues.add("INVALID_INPUT 결과의 범위·후보·판정·플래그가 계약과 다름");
			}
			return new Verification(false, false, issues);
		}

		SelectionOutcomes.Split split = SelectionOutcomes.split(cast(result), entries.values().stream()
				.map(entry -> new SelectionOutcomes.Entry((String) entry.get("companyId"),
						(String) entry.get("expectedEvaluationId")))
				.toList());
		if (split.issue() != null) {
			issues.add(split.issue());
			return new Verification(false, false, issues);
		}

		Map<String, Integer> counts = new LinkedHashMap<>();
		COUNT_KEYS.forEach(key -> counts.put(key, 0));
		counts.put("total", entries.size());
		Set<String> candidates = new LinkedHashSet<>();
		split.outcomes().forEach((companyId, outcome) -> {
			String allowed = allowed(entries.get(companyId), outcome.outcome());
			if (allowed != null) {
				issues.add("기업 " + companyId + ": " + allowed);
			}
			if (SelectionOutcomes.VERDICTS.contains(outcome.outcome())) {
				counts.merge("compared", 1, Integer::sum);
				if ("CANDIDATE".equals(outcome.outcome())) {
					counts.merge("selected", 1, Integer::sum);
					candidates.add(companyId);
				}
			} else {
				counts.merge(STATUS_COUNTS.get(outcome.outcome()), 1, Integer::sum);
			}
		});
		if (!counts.equals(reportedCounts(result.get("counts")))) {
			issues.add("Large 집계가 기업별 판정과 다름: 다시 센 값 " + counts);
		}

		Map<String, Map<?, ?>> candidateRows = candidateRows(result.get("candidates"), entries, issues);
		if (candidateRows != null && !candidateRows.keySet().equals(candidates)) {
			issues.add("후보 목록이 CANDIDATE 판정 기업과 다름");
		}
		if (candidates.size() > 3) {
			issues.add("후보가 3곳을 넘음");
		}

		int selected = counts.get("selected");
		int compared = counts.get("compared");
		int total = counts.get("total");
		int evaluated = total - counts.get("failed") - counts.get("notEvaluated") - counts.get("reviewRequired");
		String expectedCompletion = evaluated == total ? "FULL" : "PARTIAL";
		String expectedResult = selected > 0 ? "SELECTED" : compared > 0 ? "NO_CANDIDATES_AMONG_COMPARED" : "NO_COMPARABLE";
		if (!expectedCompletion.equals(completion) || !expectedResult.equals(batchResult)) {
			issues.add("completion·batchResult가 집계와 다름: " + expectedCompletion + "·" + expectedResult + "이어야 함");
		}

		boolean full = strict && "FULL".equals(expectedCompletion);
		boolean workerPublishable = full && selected >= 1 && selected <= 3;
		boolean publishable = strict && selected >= 1 && selected <= 3 && evaluated * 100 >= total * MIN_EVALUATED_PERCENT;
		boolean normalZero = full && compared >= 1 && selected == 0 && counts.get("dataInsufficient") == 0
				&& counts.get("judgmentDeferred") == 0;
		if (!Objects.equals(result.get("publishable"), workerPublishable)
				|| !Objects.equals(result.get("normalZeroCandidates"), normalZero)) {
			issues.add("Large의 publishable·normalZeroCandidates가 다시 계산한 값(" + workerPublishable + "·" + normalZero + ")과 다름");
		}
		if (!issues.isEmpty()) {
			return new Verification(false, false, issues);
		}
		if (publishable) {
			candidateRows.forEach((companyId, row) -> candidateIssues(companyId, row, entries, snapshots, issues));
		}
		return issues.isEmpty() ? new Verification(publishable, normalZero, issues) : new Verification(false, false, issues);
	}

	/** Why the request entry does not allow the outcome, or null. */
	private static String allowed(Map<?, ?> entry, String outcome) {
		String runStatus = (String) entry.get("runStatus");
		if ("FAILED".equals(runStatus) || "NOT_EVALUATED".equals(runStatus)) {
			return runStatus.equals(outcome) ? null : "실행 상태 " + runStatus + "인데 " + outcome + "로 집계됨";
		}
		if (!(entry.get("evaluation") instanceof Map<?, ?> evaluation)) {
			return "REVIEW_REQUIRED".equals(outcome) ? null : "검증하지 못한 문서인데 " + outcome + "로 집계됨";
		}
		Object status = evaluation.get("comparability") instanceof Map<?, ?> comparability ? comparability.get("status") : null;
		if ("REVIEW_REQUIRED".equals(outcome) || Objects.equals(status, outcome)) {
			return null;
		}
		if ("COMPARABLE".equals(status) && SelectionOutcomes.VERDICTS.contains(outcome)) {
			return null;
		}
		return "Small 비교 상태 " + status + "인데 " + outcome + "로 집계됨";
	}

	private static Map<String, Map<?, ?>> candidateRows(Object value, Map<String, Map<?, ?>> entries, List<String> issues) {
		if (!(value instanceof List<?> rows)) {
			issues.add("candidates가 목록이 아님");
			return null;
		}
		Map<String, Map<?, ?>> candidates = new LinkedHashMap<>();
		for (Object item : rows) {
			if (!(item instanceof Map<?, ?> row) || !(row.get("companyId") instanceof String companyId)
					|| !entries.containsKey(companyId) || candidates.putIfAbsent(companyId, row) != null
					|| !Objects.equals(row.get("evaluationId"), entries.get(companyId).get("expectedEvaluationId"))) {
				issues.add("후보 항목의 기업·평가 ID가 없거나 중복되거나 선정 요청과 다름");
				return null;
			}
		}
		return candidates;
	}

	/** Q5·Q6 of decision record §27: only the figures the selection reason and price basis cite. */
	private static void candidateIssues(String companyId, Map<?, ?> row, Map<String, Map<?, ?>> entries,
			Function<String, Map<String, Object>> snapshots, List<String> issues) {
		Set<String> ownCited = new LinkedHashSet<>();
		for (String field : List.of("selectionReason", "priceBasis")) {
			Matcher matcher = CITATION.matcher(row.get(field) instanceof String text ? text : "");
			while (matcher.find()) {
				String cited = matcher.group(1);
				String evidenceId = matcher.group(2);
				Map<?, ?> evidence = entries.containsKey(cited) ? evidence(entries.get(cited), evidenceId) : null;
				if (evidence == null) {
					issues.add("후보 " + companyId + "가 인용한 [" + cited + "/" + evidenceId + "]가 검증된 문서에 없음");
				} else if (!(evidence.get("references") instanceof List<?> refs) || refs.isEmpty()) {
					issues.add("후보 " + companyId + "가 인용한 [" + cited + "/" + evidenceId + "]에 스냅샷 출처 참조가 없음");
				} else if (cited.equals(companyId)) {
					ownCited.add(evidenceId);
				}
			}
		}
		Map<?, ?> evaluation = (Map<?, ?>) entries.get(companyId).get("evaluation");
		List<Map<?, ?>> backed = new ArrayList<>();
		if (evaluation.get("metrics") instanceof List<?> metrics) {
			for (Object item : metrics) {
				if (item instanceof Map<?, ?> metric && metric.get("evidenceIds") instanceof List<?> ids
						&& ids.stream().anyMatch(ownCited::contains)) {
					backed.add(metric);
				}
			}
		}
		if (backed.isEmpty()) {
			return;
		}
		Map<String, Object> snapshot;
		try {
			snapshot = snapshots.apply((String) entries.get(companyId).get("expectedSnapshotId"));
		} catch (RuntimeException ex) {
			issues.add("후보 " + companyId + "의 고정 스냅샷을 조회하지 못해 인용 수치를 검산하지 못함");
			return;
		}
		for (Map<?, ?> metric : backed) {
			String mismatch = MetricCheck.mismatch(metric, snapshot);
			if (mismatch != null) {
				issues.add("후보 " + companyId + "의 " + metric.get("name") + ": " + mismatch);
			}
		}
	}

	private static Map<?, ?> evidence(Map<?, ?> entry, String evidenceId) {
		if (entry.get("evaluation") instanceof Map<?, ?> evaluation && evaluation.get("evidence") instanceof List<?> items) {
			for (Object item : items) {
				if (item instanceof Map<?, ?> evidence && evidenceId.equals(evidence.get("id"))) {
					return evidence;
				}
			}
		}
		return null;
	}

	private static Map<String, Map<?, ?>> entries(Map<?, ?> request) {
		Map<String, Map<?, ?>> entries = new LinkedHashMap<>();
		if (request.get("entries") instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> entry && entry.get("companyId") instanceof String companyId) {
					entries.put(companyId, entry);
				}
			}
		}
		if (entries.isEmpty()) {
			throw new IllegalArgumentException("The selection request has no entries");
		}
		return entries;
	}

	private static Map<String, Integer> reportedCounts(Object value) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		if (value instanceof Map<?, ?> reported && reported.keySet().equals(Set.copyOf(COUNT_KEYS))) {
			for (String key : COUNT_KEYS) {
				if (!(reported.get(key) instanceof Number number) || number.doubleValue() != number.intValue()) {
					return Map.of();
				}
				counts.put(key, number.intValue());
			}
		}
		return counts;
	}

	private static boolean empty(Object value) {
		return value instanceof List<?> list && list.isEmpty();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> cast(Map<?, ?> map) {
		return (Map<String, Object>) map;
	}
}
