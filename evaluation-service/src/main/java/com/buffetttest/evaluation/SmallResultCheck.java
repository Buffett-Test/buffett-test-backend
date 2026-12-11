package com.buffetttest.evaluation;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks that a completed Small result belongs to the pinned attempt and that its cited evidence links to the
 * snapshot (EvaluationEngine API §2·§4, examples README "근거 경로에서 출처 찾기"). A non-null reason sends the
 * company to Large as {@code COMPLETED} with {@code evaluation: null}, which Large counts as REVIEW_REQUIRED.
 * Value, period, unit, formula and availability checks of key evidence are added in B03.
 */
final class SmallResultCheck {

	private SmallResultCheck() {}

	static String reviewReason(EvaluationBatch batch, String companyId, String evaluationId, String snapshotId,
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
		String conditions = conditionMismatch(batch, companyId, result);
		if (conditions != null) {
			return conditions;
		}
		return evidenceMismatch(snapshot, result.get("evidence"));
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

	private static String evidenceMismatch(Map<String, Object> snapshot, Object evidence) {
		if (!(evidence instanceof List<?> items)) {
			return "Small 응답에 근거 목록이 없음";
		}
		Set<Object> sourceIds = new HashSet<>();
		if (snapshot.get("sources") instanceof List<?> sources) {
			for (Object source : sources) {
				if (source instanceof Map<?, ?> fields) {
					sourceIds.add(fields.get("sourceId"));
				}
			}
		}
		Map<?, ?> fieldSources = snapshot.get("fieldSources") instanceof Map<?, ?> map ? map : Map.of();
		Set<Object> evidenceIds = new HashSet<>();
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
						|| !sourceIds.contains(reference.get("sourceId")) || !resolves(snapshot, path)
						|| !mappedSources(fieldSources, path).contains(reference.get("sourceId"))) {
					return "근거 " + id + "가 스냅샷의 출처와 필드로 연결되지 않음";
				}
			}
		}
		return null;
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
		if (!pointer.startsWith("/")) {
			return false;
		}
		Object node = snapshot;
		for (String raw : pointer.substring(1).split("/", -1)) {
			String token = raw.replace("~1", "/").replace("~0", "~");
			if (node instanceof Map<?, ?> map && map.containsKey(token)) {
				node = map.get(token);
			} else if (node instanceof List<?> list && token.matches("0|[1-9][0-9]*")
					&& token.length() < 10 && Integer.parseInt(token) < list.size()) {
				node = list.get(Integer.parseInt(token));
			} else {
				return false;
			}
		}
		return true;
	}
}
