package com.buffetttest.evaluation.batch;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public record EvaluationBatch(String batchId, OffsetDateTime asOf, List<Condition> conditions) {

	public EvaluationBatch {
		requireText(batchId, "batchId");
		Objects.requireNonNull(asOf, "asOf");
		conditions = List.copyOf(conditions);
		Set<String> conditionIds = new HashSet<>();
		for (Condition condition : conditions) {
			if (!conditionIds.add(condition.conditionId())) {
				throw new IllegalArgumentException("Duplicate conditionId in the batch");
			}
		}
	}

	public Map<String, Object> smallRequest(String companyId, String evaluationId, String snapshotId, Map<String, Object> snapshot) {
		requireText(companyId, "companyId");
		requireText(evaluationId, "evaluationId");
		requireText(snapshotId, "snapshotId");
		if (!companyId.equals(snapshot.get("companyId")) || !snapshotId.equals(snapshot.get("snapshotId"))
				|| !sameInstant(snapshot.get("asOf"), asOf)) {
			throw new IllegalArgumentException("Snapshot does not match the company, snapshotId or cutoff");
		}
		List<Condition> applicable = conditions.stream()
				.filter(condition -> "ALL".equals(condition.target()) || companyId.equals(condition.target()))
				.toList();
		return Map.of("meta", meta(), "companyId", companyId, "evaluationId", evaluationId,
				"snapshotId", snapshotId, "snapshot", snapshot, "conditions", applicable);
	}

	/**
	 * With the company type the screening used, left out when unknown. Nothing else of the screening goes to the model:
	 * the figures behind its warnings are in the snapshot, and scores and ranks must not sway the evaluation.
	 */
	public Map<String, Object> smallRequest(String companyId, String evaluationId, String snapshotId,
			Map<String, Object> snapshot, String companyType) {
		Map<String, Object> request = new LinkedHashMap<>(smallRequest(companyId, evaluationId, snapshotId, snapshot));
		if (companyType != null) {
			request.put("screeningContext", Map.of("companyType", companyType));
		}
		return request;
	}

	public Map<String, Object> selectionRequest(String selectionId, List<SelectionEntry> entries) {
		requireText(selectionId, "selectionId");
		if (entries.isEmpty()) {
			throw new IllegalArgumentException("The selection requires a batch of companies");
		}
		Set<String> companies = new HashSet<>();
		Set<String> evaluations = new HashSet<>();
		for (SelectionEntry entry : entries) {
			if (!companies.add(entry.companyId())
					|| (entry.expectedEvaluationId() != null && !evaluations.add(entry.expectedEvaluationId()))) {
				throw new IllegalArgumentException("Duplicate companyId or evaluationId in the selection");
			}
		}
		return Map.of("meta", meta(), "selectionId", selectionId, "conditions", conditions,
				"entries", entries.stream().map(this::selectionEntry).toList());
	}

	private Map<String, Object> selectionEntry(SelectionEntry entry) {
		Map<String, Object> document = entry.evaluation();
		String reason = entry.reviewReason();
		if (document != null && !matchesSmall(entry, document)) {
			document = null;
			reason = "Small response does not match batch metadata or expected IDs";
		}
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("companyId", entry.companyId());
		body.put("expectedEvaluationId", entry.expectedEvaluationId());
		body.put("expectedSnapshotId", entry.expectedSnapshotId());
		body.put("runStatus", entry.runStatus().name());
		body.put("evaluation", document);
		if (reason != null) {
			body.put("reviewReason", reason);
		}
		return body;
	}

	private boolean matchesSmall(SelectionEntry entry, Map<String, Object> document) {
		return entry.companyId().equals(document.get("companyId"))
				&& entry.expectedEvaluationId().equals(document.get("evaluationId"))
				&& entry.expectedSnapshotId().equals(document.get("snapshotId"))
				&& matchesMeta(document.get("meta"));
	}

	public boolean matchesMeta(Object value) {
		return value instanceof Map<?, ?> meta
				&& Integer.valueOf(2).equals(meta.get("contractVersion"))
				&& batchId.equals(meta.get("batchId"))
				&& sameInstant(meta.get("asOf"), asOf)
				&& "D0".equals(meta.get("variant"))
				&& "STRICT".equals(meta.get("timeMode"));
	}

	private Map<String, Object> meta() {
		return Map.of("contractVersion", 2, "batchId", batchId, "asOf", asOf.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
				"variant", "D0", "timeMode", "STRICT");
	}

	public static boolean sameInstant(Object value, OffsetDateTime expected) {
		if (!(value instanceof String timestamp)) {
			return false;
		}
		try {
			return expected.isEqual(OffsetDateTime.parse(timestamp));
		} catch (DateTimeParseException ex) {
			return false;
		}
	}

	private static void requireText(String value, String field) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(field + " is required");
		}
	}

	public record Condition(String conditionId, String target, String criterion, String requiredEvidence) {
		public Condition {
			requireText(conditionId, "conditionId");
			requireText(target, "target");
			requireText(criterion, "criterion");
			requireText(requiredEvidence, "requiredEvidence");
		}
	}

	public enum RunStatus { COMPLETED, FAILED, NOT_EVALUATED }

	// Only pass a Small document after its evidence has been verified. Otherwise pass a review reason.
	public record SelectionEntry(String companyId, String expectedEvaluationId, String expectedSnapshotId,
			RunStatus runStatus, Map<String, Object> evaluation, String reviewReason) {

		public SelectionEntry {
			requireText(companyId, "companyId");
			Objects.requireNonNull(runStatus, "runStatus");
			if (runStatus == RunStatus.COMPLETED) {
				requireText(expectedEvaluationId, "expectedEvaluationId");
				requireText(expectedSnapshotId, "expectedSnapshotId");
				if (evaluation == null) {
					requireText(reviewReason, "reviewReason");
				} else if (reviewReason != null) {
					throw new IllegalArgumentException("Supply either a verified evaluation or a review reason");
				}
			} else if (evaluation != null || reviewReason != null) {
				throw new IllegalArgumentException("Unfinished evaluation cannot carry a document or review reason");
			}
		}
	}
}
