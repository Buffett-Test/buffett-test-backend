package com.buffetttest.evaluation.verification;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.buffetttest.evaluation.batch.EvaluationBatch;

/**
 * Checks a completed Small result before it goes to Large (EvaluationEngine API §2·§4, evaluation contract v2 §3·§6,
 * snapshot schema §2): it belongs to the pinned attempt, its condition checks match the batch list, its four common
 * metrics have a valid state, a comparable STRICT result is time-verified, and every cited snapshot path links to the
 * mapped source whose version was available by the batch cutoff. A non-null reason sends the company to Large as
 * {@code COMPLETED} with {@code evaluation: null}, which Large counts as REVIEW_REQUIRED. The values of the figures a
 * candidate cites are checked after Large, in {@link SelectionVerification}.
 */
public final class SmallResultCheck {

	/** Common metrics and the unit Small reports each in (decision record §27). */
	public static final Map<String, String> METRIC_UNITS = Map.of("PER", "배", "PBR", "배", "ROE", "%", "FCF_YIELD", "%");
	static final Set<String> VALUE_TYPES = Set.of("PROVIDED", "CALCULATED", "NOT_AVAILABLE");
	static final Set<String> COMPARABILITY = Set.of("COMPARABLE", "DATA_INSUFFICIENT", "JUDGMENT_DEFERRED",
			"MINIMUM_CONDITION_FAILED");
	static final Set<String> TIME_STATUS = Set.of("VERIFIED", "UNVERIFIED", "CONTAMINATED");
	static final Set<String> AVAILABILITY_METHODS = Set.of("SOURCE_RECORD", "ARCHIVED_RESPONSE");

	private SmallResultCheck() {}

	public static String reviewReason(EvaluationBatch batch, String companyId, String evaluationId, String snapshotId,
			Map<String, Object> snapshot, Map<?, ?> result) {
		if (!companyId.equals(result.get("companyId")) || !evaluationId.equals(result.get("evaluationId"))
				|| !batch.matchesMeta(result.get("meta"))) {
			return "Small 응답의 기업·평가 ID 또는 meta가 요청과 다름";
		}
		if (!snapshotId.equals(result.get("snapshotId"))) {
			return "Small 응답의 스냅샷 ID가 배치에 고정된 스냅샷과 다름";
		}
		if (!companyId.equals(snapshot.get("companyId")) || !snapshotId.equals(snapshot.get("snapshotId"))
				|| !EvaluationBatch.sameInstant(snapshot.get("asOf"), batch.asOf())) {
			return "검증에 쓴 스냅샷이 기업·스냅샷 ID 또는 마감과 다름";
		}
		String time = timeMismatch(result);
		if (time != null) {
			return time;
		}
		String conditions = conditionMismatch(batch, companyId, result);
		if (conditions != null) {
			return conditions;
		}
		Set<String> evidenceIds = new HashSet<>();
		String evidence = evidenceMismatch(batch, snapshot, result.get("evidence"), evidenceIds);
		return evidence != null ? evidence : metricsMismatch(result.get("metrics"), evidenceIds);
	}

	/** Batches run in STRICT mode, where COMPARABLE requires VERIFIED (contract v2 §3 시점 상태). */
	private static String timeMismatch(Map<?, ?> result) {
		if (!(result.get("comparability") instanceof Map<?, ?> comparability)
				|| !COMPARABILITY.contains(comparability.get("status"))
				|| !TIME_STATUS.contains(comparability.get("timeStatus"))) {
			return "Small 응답의 비교 상태 또는 시점 상태가 계약 값이 아님";
		}
		if ("COMPARABLE".equals(comparability.get("status")) && !"VERIFIED".equals(comparability.get("timeStatus"))) {
			return "STRICT 배치에서 비교 가능으로 판정했지만 시점 상태가 VERIFIED가 아님";
		}
		return null;
	}

	private static String conditionMismatch(EvaluationBatch batch, String companyId, Map<?, ?> result) {
		Set<String> expected = new HashSet<>();
		for (EvaluationBatch.Condition condition : batch.conditions()) {
			if ("ALL".equals(condition.target()) || companyId.equals(condition.target())) {
				expected.add(condition.conditionId());
			}
		}
		if (!(result.get("comparability") instanceof Map<?, ?> comparability)
				|| !(comparability.get("conditionChecks") instanceof List<?> checks)) {
			return "Small 응답에 승인 조건 점검이 없음";
		}
		Set<Object> reported = new HashSet<>();
		for (Object check : checks) {
			if (!(check instanceof Map<?, ?> fields) || !reported.add(fields.get("conditionId"))) {
				return "Small 응답의 승인 조건 점검이 중복되거나 형식이 다름";
			}
		}
		return reported.equals(expected) ? null : "Small 응답의 승인 조건 점검이 배치 승인 목록과 다름";
	}

	private static String evidenceMismatch(EvaluationBatch batch, Map<String, Object> snapshot, Object evidence,
			Set<String> evidenceIds) {
		if (!(evidence instanceof List<?> items)) {
			return "Small 응답에 근거 목록이 없음";
		}
		Map<Object, Map<?, ?>> sources = sources(snapshot);
		Map<?, ?> fieldSources = snapshot.get("fieldSources") instanceof Map<?, ?> map ? map : Map.of();
		for (Object item : items) {
			if (!(item instanceof Map<?, ?> fields) || !(fields.get("id") instanceof String id) || !evidenceIds.add(id)) {
				return "Small 응답의 근거 ID가 없거나 중복됨";
			}
			Object references = fields.get("references");
			if (references == null) {
				continue;
			}
			if (!(references instanceof List<?> refs)) {
				return "근거 " + id + "의 출처 참조 형식이 다름";
			}
			for (Object ref : refs) {
				if (!(ref instanceof Map<?, ?> reference) || !(reference.get("path") instanceof String path)
						|| !sources.containsKey(reference.get("sourceId")) || !resolves(snapshot, path)
						|| !mappedSources(fieldSources, path).contains(reference.get("sourceId"))) {
					return "근거 " + id + "가 스냅샷의 출처와 필드로 연결되지 않음";
				}
				if (!availableBy(reference.get("sourceId"), sources, batch.asOf(), new HashSet<>())) {
					return "근거 " + id + "의 출처 " + reference.get("sourceId") + "가 마감까지 가용했음을 확인할 수 없음";
				}
			}
		}
		return null;
	}

	/**
	 * The source names the version it used and a confirmed availability no later than the cutoff. A derived source
	 * also needs every input to qualify (snapshot schema §2).
	 */
	private static boolean availableBy(Object sourceId, Map<Object, Map<?, ?>> sources, OffsetDateTime cutoff,
			Set<Object> visiting) {
		Map<?, ?> source = sources.get(sourceId);
		if (source == null || !visiting.add(sourceId) || !(source.get("versionId") instanceof String version)
				|| version.isBlank() || !(source.get("availability") instanceof Map<?, ?> availability)
				|| !AVAILABILITY_METHODS.contains(availability.get("method"))
				|| !(availability.get("availableBy") instanceof String availableBy)) {
			return false;
		}
		try {
			if (OffsetDateTime.parse(availableBy).isAfter(cutoff)) {
				return false;
			}
		} catch (DateTimeParseException ex) {
			return false;
		}
		if ("DERIVED".equals(source.get("kind"))) {
			if (!(source.get("inputSourceIds") instanceof List<?> inputs) || inputs.isEmpty()) {
				return false;
			}
			for (Object input : inputs) {
				if (!availableBy(input, sources, cutoff, visiting)) {
					return false;
				}
			}
		}
		return true;
	}

	/** The four common metrics, each once, in a valid state (contract v2 §6, EvaluationEngine API §2). */
	private static String metricsMismatch(Object metrics, Set<String> evidenceIds) {
		if (!(metrics instanceof List<?> items)) {
			return "Small 응답에 공통 지표 목록이 없음";
		}
		Set<Object> names = new HashSet<>();
		for (Object item : items) {
			if (!(item instanceof Map<?, ?> metric) || !METRIC_UNITS.containsKey(metric.get("name"))
					|| !names.add(metric.get("name"))) {
				return "Small 응답의 공통 지표가 PER·PBR·ROE·FCF_YIELD 각 한 번이 아님";
			}
			String name = (String) metric.get("name");
			if (!VALUE_TYPES.contains(metric.get("valueType")) || !(metric.get("evidenceIds") instanceof List<?> cited)) {
				return "지표 " + name + "의 값 구분 또는 근거 목록이 계약과 다름";
			}
			if ("NOT_AVAILABLE".equals(metric.get("valueType"))) {
				if (metric.get("value") != null || !(metric.get("method") instanceof String reason) || reason.isBlank()) {
					return "지표 " + name + "의 산출 불가 표시에 값이 있거나 사유가 없음";
				}
			} else if (!(metric.get("value") instanceof Number value) || !Double.isFinite(value.doubleValue())
					|| !METRIC_UNITS.get(name).equals(metric.get("unit"))
					|| !(metric.get("period") instanceof String period) || period.isBlank() || cited.isEmpty()) {
				return "지표 " + name + "의 값·단위·기간·근거가 계약과 다름";
			}
			for (Object id : cited) {
				if (!evidenceIds.contains(id)) {
					return "지표 " + name + "가 근거 목록에 없는 근거를 인용함";
				}
			}
		}
		return names.size() == METRIC_UNITS.size() ? null : "Small 응답의 공통 지표가 PER·PBR·ROE·FCF_YIELD 각 한 번이 아님";
	}

	private static Map<Object, Map<?, ?>> sources(Map<String, Object> snapshot) {
		Map<Object, Map<?, ?>> sources = new HashMap<>();
		if (snapshot.get("sources") instanceof List<?> list) {
			for (Object source : list) {
				if (source instanceof Map<?, ?> fields) {
					sources.putIfAbsent(fields.get("sourceId"), fields);
				}
			}
		}
		return sources;
	}

	/** Sources of the longest {@code fieldSources} key that equals the path or is one of its ancestors. */
	private static List<?> mappedSources(Map<?, ?> fieldSources, String path) {
		String best = null;
		for (Object key : fieldSources.keySet()) {
			if (key instanceof String prefix && (path.equals(prefix) || path.startsWith(prefix + "/"))
					&& (best == null || prefix.length() > best.length())) {
				best = prefix;
			}
		}
		return best != null && fieldSources.get(best) instanceof List<?> ids ? ids : List.of();
	}

	/** RFC 6901 pointer into the snapshot body. */
	static boolean resolves(Map<String, Object> snapshot, String pointer) {
		return pointer.startsWith("/") && at(snapshot, pointer) != MISSING;
	}

	private static final Object MISSING = new Object();

	/** The value at an RFC 6901 pointer, or {@link #MISSING}. */
	static Object at(Object root, String pointer) {
		if (pointer.isEmpty()) {
			return root;
		}
		Object node = root;
		for (String raw : pointer.substring(1).split("/", -1)) {
			String token = raw.replace("~1", "/").replace("~0", "~");
			if (node instanceof Map<?, ?> map && map.containsKey(token)) {
				node = map.get(token);
			} else if (node instanceof List<?> list && token.matches("0|[1-9][0-9]*")
					&& token.length() < 10 && Integer.parseInt(token) < list.size()) {
				node = list.get(Integer.parseInt(token));
			} else {
				return MISSING;
			}
		}
		return node;
	}
}
