package com.buffetttest.evaluation;

import static com.buffetttest.evaluation.SmallResultCheckTest.BATCH;
import static com.buffetttest.evaluation.SmallResultCheckTest.SNAPSHOT_ID;
import static com.buffetttest.evaluation.SmallResultCheckTest.ref;
import static com.buffetttest.evaluation.SmallResultCheckTest.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import com.buffetttest.evaluation.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.SelectionVerification.Verification;

/** B03-02: the evaluation service's own check of a Large result, on the real Samsung Electronics snapshot. */
class SelectionVerificationTest {

	private static final String SAMSUNG = "005930";
	private static final String ROW = "/sections/coreFinancials/rows/3";
	private static final String ROE_PATH = "/sections/valuation/annualMetrics/2/value";

	private final Map<String, Object> snapshot = SmallResultCheckTest.snapshot(SAMSUNG);
	private final Function<String, Map<String, Object>> snapshots = id -> {
		assertEquals(SNAPSHOT_ID, id);
		return snapshot;
	};

	// --- Small: metrics and availability before Large ---

	@Test
	void smallMetricsMustBeTheFourCommonOnesInAValidState() {
		assertNull(small(roe(10.85)));
		Map<String, Object> missing = smallDocument(roe(10.85));
		((List<?>) missing.get("metrics")).remove(0);
		assertTrue(reason(missing).contains("각 한 번"));
		Map<String, Object> extra = smallDocument(roe(10.85));
		@SuppressWarnings("unchecked")
		List<Object> metrics = (List<Object>) extra.get("metrics");
		metrics.add(SmallResultCheckTest.notAvailable("ROIC"));
		assertTrue(reason(extra).contains("각 한 번"));

		Map<String, Object> wrongUnit = roe(10.85);
		wrongUnit.put("unit", "배");
		assertTrue(small(wrongUnit).contains("ROE"));
		Map<String, Object> valueWhileNotAvailable = SmallResultCheckTest.notAvailable("ROE");
		valueWhileNotAvailable.put("value", 1);
		assertTrue(small(valueWhileNotAvailable).contains("산출 불가"));
		Map<String, Object> unknownEvidence = roe(10.85);
		unknownEvidence.put("evidenceIds", List.of("E09"));
		assertTrue(small(unknownEvidence).contains("근거 목록에 없는"));
	}

	@Test
	void strictComparableResultsMustBeTimeVerified() {
		Map<String, Object> document = smallDocument(roe(10.85));
		document.put("comparability", Map.of("status", "COMPARABLE", "timeStatus", "UNVERIFIED", "conditionChecks", List.of()));
		assertTrue(reason(document).contains("VERIFIED"));
		document.put("comparability", Map.of("status", "DATA_INSUFFICIENT", "timeStatus", "UNVERIFIED", "conditionChecks", List.of()));
		assertNull(reason(document));
	}

	@Test
	void citedSourcesMustHaveBeenAvailableByTheCutoff() {
		// S8 (ECOS) was archived on 2026-12-10, after the 2026-12-05 cutoff of the batch.
		Map<String, Object> late = copy(snapshot);
		late.put("fieldSources", Map.of("/sections/macroIndicators", List.of("S8")));
		@SuppressWarnings("unchecked")
		var macro = (Map<String, Object>) late.get("sections");
		macro.put("macroIndicators", List.of(Map.of("value", 1)));
		assertTrue(SmallResultCheck.reviewReason(BATCH, SAMSUNG, "EV-1", SNAPSHOT_ID, late,
				result(SAMSUNG, "EV-1", SNAPSHOT_ID, ref("S8", "/sections/macroIndicators/0/value"))).contains("마감까지"));

		// A derived source qualifies only when every input does.
		Map<String, Object> derived = copy(snapshot);
		@SuppressWarnings("unchecked")
		List<Object> sources = new ArrayList<>((List<Object>) derived.get("sources"));
		sources.add(Map.of("sourceId", "S13", "kind", "DERIVED", "versionId", "calc-1", "inputSourceIds", List.of("S2", "S8"),
				"availability", Map.of("availableBy", "2026-11-17T00:00:00+09:00", "method", "SOURCE_RECORD")));
		derived.put("sources", sources);
		derived.put("fieldSources", Map.of(ROW, List.of("S13")));
		assertTrue(SmallResultCheck.reviewReason(BATCH, SAMSUNG, "EV-1", SNAPSHOT_ID, derived,
				result(SAMSUNG, "EV-1", SNAPSHOT_ID, ref("S13", ROW + "/period"))).contains("S13"));
		sources.set(sources.size() - 1, Map.of("sourceId", "S13", "kind", "DERIVED", "versionId", "calc-1",
				"inputSourceIds", List.of("S2"),
				"availability", Map.of("availableBy", "2026-11-17T00:00:00+09:00", "method", "SOURCE_RECORD")));
		assertNull(SmallResultCheck.reviewReason(BATCH, SAMSUNG, "EV-1", SNAPSHOT_ID, derived,
				result(SAMSUNG, "EV-1", SNAPSHOT_ID, ref("S13", ROW + "/period"))));
	}

	// --- Large: counts, candidates and flags ---

	@Test
	void aConsistentSelectionIsPublishable() {
		Verification verification = verify(request(), selected());
		assertEquals(List.of(), verification.issues());
		assertTrue(verification.publishable());
		assertFalse(verification.normalZeroCandidates());
	}

	@Test
	void aComparedBatchWithoutCandidatesIsANormalZero() {
		var result = selected();
		result.put("batchResult", "NO_CANDIDATES_AMONG_COMPARED");
		result.put("publishable", false);
		result.put("normalZeroCandidates", true);
		result.put("candidates", List.of());
		result.put("verdicts", List.of(verdict(SAMSUNG, "EV-1", "NOT_APPLICABLE")));
		result.put("counts", counts(1, 1, 0, 0, 0));
		Verification verification = verify(request(), result);
		assertEquals(List.of(), verification.issues());
		assertTrue(verification.normalZeroCandidates());
		assertFalse(verification.publishable());
	}

	@Test
	void countsAndFlagsAreRecomputedFromTheOutcomes() {
		var wrongCounts = selected();
		wrongCounts.put("counts", counts(1, 1, 0, 0, 0));
		assertBlocked(verify(request(), wrongCounts), "집계");

		var wrongFlag = selected();
		wrongFlag.put("publishable", false);
		assertBlocked(verify(request(), wrongFlag), "publishable");

		var wrongResult = selected();
		wrongResult.put("batchResult", "NO_COMPARABLE");
		assertBlocked(verify(request(), wrongResult), "batchResult");
	}

	@Test
	void aSmallPartialBatchIsNotPublishable() {
		var request = request(new SelectionEntry("000660", null, null, RunStatus.NOT_EVALUATED, null, null));
		var result = selected();
		result.put("completion", "PARTIAL");
		result.put("publishable", false);
		result.put("notCompared", List.of(Map.of("companyId", "000660", "status", "NOT_EVALUATED", "reason", "fixture")));
		var partialCounts = counts(2, 1, 1, 0, 0);
		partialCounts.put("notEvaluated", 1);
		result.put("counts", partialCounts);
		Verification verification = verify(request, result);
		assertEquals(List.of(), verification.issues());
		assertFalse(verification.publishable());

		// Large claiming the unevaluated company was compared contradicts its run status.
		result.put("notCompared", List.of());
		result.put("verdicts", List.of(verdict(SAMSUNG, "EV-1", "CANDIDATE"), verdict("000660", null, "NOT_APPLICABLE")));
		assertBlocked(verify(request, result), "000660");
	}

	@Test
	void aPartialBatchWithAtLeastNineTenthsEvaluatedIsPublishable() {
		assertTrue(partial(30, 3).publishable(), "27 of 30");
		assertFalse(partial(30, 4).publishable(), "26 of 30");
		assertTrue(partial(10, 1).publishable(), "9 of 10");
		assertFalse(partial(9, 1).publishable(), "8 of 9");
		assertEquals(List.of(), partial(30, 4).issues(), "too few evaluated is not a defect of the result");
	}

	@Test
	void aPartialBatchIsStillCheckedLikeAFullOne() {
		var request = partialRequest(30, 2);
		var result = partialResult(30, 2);
		result.put("candidates", List.of(candidate(SAMSUNG, "EV-1", "[005930/E09]")));
		assertBlocked(verify(request, result), "검증된 문서에 없음");

		// The worker's own flag keeps its meaning (contract v2 §5: FULL only); the service decides on publication.
		result = partialResult(30, 2);
		result.put("publishable", true);
		assertBlocked(verify(request, result), "publishable");
	}

	@Test
	void aPartialBatchWithoutCandidatesIsNotANormalZero() {
		var result = partialResult(30, 1);
		result.put("batchResult", "NO_CANDIDATES_AMONG_COMPARED");
		result.put("candidates", List.of());
		result.put("verdicts", List.of(verdict(SAMSUNG, "EV-1", "NOT_APPLICABLE")));
		@SuppressWarnings("unchecked")
		var counts = (Map<String, Object>) result.get("counts");
		counts.put("selected", 0);
		Verification verification = verify(partialRequest(30, 1), result);
		assertEquals(List.of(), verification.issues());
		assertFalse(verification.publishable());
		assertFalse(verification.normalZeroCandidates(), "a missing company might have been a candidate");
	}

	@Test
	void aVerdictOnADocumentThatFailedTheCheckIsBlocked() {
		var request = request(new SelectionEntry("000660", "EV-2", "SN-2", RunStatus.COMPLETED, null, "근거 불일치"));
		var result = selected();
		result.put("verdicts", List.of(verdict(SAMSUNG, "EV-1", "CANDIDATE"), verdict("000660", "EV-2", "NOT_APPLICABLE")));
		result.put("counts", counts(2, 2, 1, 0, 0));
		assertBlocked(verify(request, result), "검증하지 못한 문서");
	}

	@Test
	void candidatesMustBeTheCandidateVerdictsAndAtMostThree() {
		var result = selected();
		result.put("candidates", List.of());
		assertBlocked(verify(request(), result), "후보 목록");

		List<SelectionEntry> entries = new ArrayList<>();
		List<Object> verdicts = new ArrayList<>();
		List<Object> candidates = new ArrayList<>();
		for (int i = 1; i <= 4; i++) {
			String company = "C" + i;
			entries.add(new SelectionEntry(company, "EV-" + company, "SN-" + company, RunStatus.COMPLETED,
					document(company, "EV-" + company, "SN-" + company), null));
			verdicts.add(verdict(company, "EV-" + company, "CANDIDATE"));
			candidates.add(candidate(company, "EV-" + company, "[" + company + "/E01]"));
		}
		var many = selected();
		many.put("verdicts", verdicts);
		many.put("candidates", candidates);
		many.put("counts", counts(4, 4, 4, 0, 0));
		Verification verification = SelectionVerification.verify(BATCH.selectionRequest("SEL-1", entries), many,
				id -> snapshot);
		assertBlocked(verification, "3곳");
	}

	@Test
	void anInvalidInputResultHasNoOutcomeAndIsNotPublishable() {
		Map<String, Object> invalid = new HashMap<>(Map.of("meta", BATCH.selectionRequest("SEL-1", List.of(entry())).get("meta"),
				"selectionId", "SEL-1", "completion", "INVALID", "batchResult", "INVALID_INPUT", "publishable", false,
				"normalZeroCandidates", false, "counts", counts(0, 0, 0, 0, 0), "candidates", List.of(),
				"verdicts", List.of(), "notCompared", List.of()));
		assertEquals(List.of(), verify(request(), invalid).issues());
		invalid.put("publishable", true);
		assertBlocked(verify(request(), invalid), "INVALID_INPUT");
	}

	// --- Large: the figures a publishable candidate cites ---

	@Test
	void aCitedMetricIsComparedWithTheProvidedSnapshotValueAtTwoDecimals() {
		// Snapshot ROE is 0.108483, i.e. 10.85%.
		assertEquals(List.of(), verify(request(roe(10.848)), selected()).issues());
		assertBlocked(verify(request(roe(10.86)), selected()), "10.86");
		assertBlocked(verify(request(roe(0.108483)), selected()), "ROE");
	}

	@Test
	void aMetricTheCandidateDoesNotCiteIsNotCompared() {
		var metric = roe(99);
		metric.put("evidenceIds", List.of("E02"));
		var request = request(metric);
		assertEquals(List.of(), verify(request, selected()).issues());
	}

	@Test
	void aDifferentPeriodOrScopeIsBlocked() {
		var period = roe(10.85);
		period.put("period", "FY2024");
		assertBlocked(verify(request(period), selected()), "기간");
		var scope = roe(10.85);
		scope.put("scope", "연결");
		assertBlocked(verify(request(scope), selected()), "범위");
	}

	@Test
	void aWithheldProvidedValueIsRecomputedFromTheSameComponents() {
		// PER is withheld (null) and the snapshot has no market cap: a reported PER cannot be checked.
		var per = metric("PER", 9.49, "배");
		assertBlocked(verify(request(per), selected()), "다시 계산할 수 없는데");

		// With the market cap, PER = market cap ÷ FY2025 controlling net income.
		@SuppressWarnings("unchecked")
		var valuation = (Map<String, Object>) ((Map<String, Object>) snapshot.get("sections")).get("valuation");
		valuation.put("marketCap", 420_000_000_000_000L);
		assertEquals(List.of(), verify(request(metric("PER", 9.49, "배")), selected()).issues());
		assertBlocked(verify(request(metric("PER", 9.5, "배")), selected()), "9.49");
	}

	@Test
	void anFcfYieldWithoutIntangibleInvestmentIsNotCompared() {
		// This sample predates intangible investment in the formula (decision record §27, Q1 fallback).
		@SuppressWarnings("unchecked")
		var metrics = (List<Map<String, Object>>) ((Map<String, Object>) ((Map<String, Object>) snapshot.get("sections"))
				.get("valuation")).get("annualMetrics");
		metrics.get(4).put("value", 0.0312);
		assertEquals(List.of(), verify(request(metric("FCF_YIELD", 5.0, "%")), selected()).issues());
		metrics.get(4).put("formula", "(영업현금흐름 − 유·무형자산 취득) ÷ 시가총액");
		assertBlocked(verify(request(metric("FCF_YIELD", 5.0, "%")), selected()), "3.12");

		// Withheld value: (FY2025 cfo 85.315조 − capex 47.522조) ÷ market cap 420조 = 9.00%.
		metrics.get(4).put("value", null);
		assertBlocked(verify(request(metric("FCF_YIELD", 9.0, "%")), selected()), "다시 계산할 수 없는데");
		@SuppressWarnings("unchecked")
		var valuation = (Map<String, Object>) ((Map<String, Object>) snapshot.get("sections")).get("valuation");
		valuation.put("marketCap", 420_000_000_000_000L);
		assertEquals(List.of(), verify(request(metric("FCF_YIELD", 9.0, "%")), selected()).issues());
		assertBlocked(verify(request(metric("FCF_YIELD", 9.1, "%")), selected()), "9.00");
	}

	@Test
	void citationsMustNameEvidenceWithSnapshotReferences() {
		var result = selected();
		result.put("candidates", List.of(candidate(SAMSUNG, "EV-1", "[005930/E07]")));
		assertBlocked(verify(request(), result), "E07");
	}

	@Test
	void anUnreadableSnapshotBlocksACandidateWithCitedFigures() {
		Verification verification = SelectionVerification.verify(request(roe(10.85)), selected(), id -> {
			throw new IllegalStateException("data service down");
		});
		assertBlocked(verification, "스냅샷을 조회하지 못해");
	}

	@Test
	void aVerificationWithIssuesCannotCarryAFlag() {
		assertThrows(IllegalArgumentException.class, () -> new Verification(true, false, List.of("x")));
	}

	// --- fixtures ---

	private static void assertBlocked(Verification verification, String issue) {
		assertFalse(verification.publishable());
		assertFalse(verification.normalZeroCandidates());
		assertTrue(verification.issues().stream().anyMatch(text -> text.contains(issue)), verification.issues().toString());
	}

	private Verification verify(Map<String, Object> request, Map<String, Object> result) {
		return SelectionVerification.verify(request, result, snapshots);
	}

	private Verification partial(int total, int unresolved) {
		return verify(partialRequest(total, unresolved), partialResult(total, unresolved));
	}

	/** Samsung, then companies that failed, then companies evaluated as short of data. */
	private static Map<String, Object> partialRequest(int total, int unresolved) {
		SelectionEntry[] others = new SelectionEntry[total - 1];
		for (int i = 0; i < others.length; i++) {
			Map<String, Object> shortOfData = document("X" + i, "EV-X" + i, "SN-X" + i);
			shortOfData.put("comparability", Map.of("status", "DATA_INSUFFICIENT"));
			others[i] = i < unresolved
					? new SelectionEntry("X" + i, "EV-X" + i, "SN-X" + i, RunStatus.FAILED, null, null)
					: new SelectionEntry("X" + i, "EV-X" + i, "SN-X" + i, RunStatus.COMPLETED,
							shortOfData, null);
		}
		return request(others);
	}

	private static Map<String, Object> partialResult(int total, int unresolved) {
		var result = selected();
		result.put("completion", "PARTIAL");
		result.put("publishable", false);
		List<Object> notCompared = new ArrayList<>();
		for (int i = 0; i < total - 1; i++) {
			notCompared.add(Map.of("companyId", "X" + i, "evaluationId", "EV-X" + i, "status",
					i < unresolved ? "FAILED" : "DATA_INSUFFICIENT", "reason", "fixture"));
		}
		result.put("notCompared", notCompared);
		var counts = counts(total, 1, 1, total - 1 - unresolved, 0);
		counts.put("failed", unresolved);
		result.put("counts", counts);
		return result;
	}

	private String small(Map<String, Object> metric) {
		return reason(smallDocument(metric));
	}

	private String reason(Map<String, Object> document) {
		return SmallResultCheck.reviewReason(BATCH, SAMSUNG, "EV-1", SNAPSHOT_ID, snapshot, document);
	}

	private static Map<String, Object> request(SelectionEntry... others) {
		List<SelectionEntry> entries = new ArrayList<>(List.of(entry()));
		entries.addAll(List.of(others));
		return BATCH.selectionRequest("SEL-1", entries);
	}

	private static Map<String, Object> request(Map<String, Object> metric) {
		return BATCH.selectionRequest("SEL-1", List.of(new SelectionEntry(SAMSUNG, "EV-1", SNAPSHOT_ID,
				RunStatus.COMPLETED, smallDocument(metric), null)));
	}

	private static SelectionEntry entry() {
		return new SelectionEntry(SAMSUNG, "EV-1", SNAPSHOT_ID, RunStatus.COMPLETED, smallDocument(null), null);
	}

	private static Map<String, Object> document(String companyId, String evaluationId, String snapshotId) {
		return result(companyId, evaluationId, snapshotId, ref("S2", ROW + "/period"));
	}

	/** A comparable Small result whose E01 is the ROE row, with the given metric replacing its N/A entry. */
	private static Map<String, Object> smallDocument(Map<String, Object> metric) {
		Map<String, Object> document = result(SAMSUNG, "EV-1", SNAPSHOT_ID, ref("S2", ROW + "/netIncomeControlling"),
				ref("S2", ROW + "/equityControlling"));
		List<Object> evidence = new ArrayList<>((List<?>) document.get("evidence"));
		evidence.add(Map.of("id", "E02", "references", List.of(ref("S2", ROE_PATH))));
		document.put("evidence", evidence);
		List<Object> metrics = new ArrayList<>();
		for (Object item : (List<?>) document.get("metrics")) {
			Map<?, ?> existing = (Map<?, ?>) item;
			metrics.add(metric != null && metric.get("name").equals(existing.get("name")) ? metric : existing);
		}
		document.put("metrics", metrics);
		return document;
	}

	private static Map<String, Object> roe(double value) {
		return metric("ROE", value, "%");
	}

	private static Map<String, Object> metric(String name, double value, String unit) {
		Map<String, Object> metric = new HashMap<>();
		metric.put("name", name);
		metric.put("value", value);
		metric.put("period", "FY2025");
		metric.put("unit", unit);
		metric.put("scope", "ROE".equals(name) || "PER".equals(name) ? "연결 지배주주" : "연결");
		metric.put("valueType", "PROVIDED");
		metric.put("method", "스냅샷 제공값");
		metric.put("evidenceIds", List.of("E01"));
		return metric;
	}

	/** The Large result of the one-company request: FULL, Samsung selected and citing E01. */
	private static Map<String, Object> selected() {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("meta", BATCH.selectionRequest("SEL-1", List.of(entry())).get("meta"));
		result.put("selectionId", "SEL-1");
		result.put("completion", "FULL");
		result.put("batchResult", "SELECTED");
		result.put("publishable", true);
		result.put("normalZeroCandidates", false);
		result.put("counts", counts(1, 1, 1, 0, 0));
		result.put("candidates", List.of(candidate(SAMSUNG, "EV-1", "[005930/E01]")));
		result.put("verdicts", List.of(verdict(SAMSUNG, "EV-1", "CANDIDATE")));
		result.put("notCompared", List.of());
		return result;
	}

	private static Map<String, Object> candidate(String companyId, String evaluationId, String citation) {
		return Map.of("companyId", companyId, "evaluationId", evaluationId, "selectionReason", "수익성 유지 " + citation,
				"priceBasis", "가격 부담 낮음 " + citation);
	}

	private static Map<String, Object> verdict(String companyId, String evaluationId, String verdict) {
		Map<String, Object> row = new HashMap<>();
		row.put("companyId", companyId);
		row.put("evaluationId", evaluationId);
		row.put("verdict", verdict);
		row.put("reason", "fixture");
		return row;
	}

	private static Map<String, Object> counts(int total, int compared, int selected, int dataInsufficient,
			int judgmentDeferred) {
		Map<String, Object> counts = new LinkedHashMap<>();
		counts.put("total", total);
		counts.put("compared", compared);
		counts.put("selected", selected);
		counts.put("dataInsufficient", dataInsufficient);
		counts.put("judgmentDeferred", judgmentDeferred);
		counts.put("minimumConditionFailed", 0);
		counts.put("failed", 0);
		counts.put("notEvaluated", 0);
		counts.put("reviewRequired", 0);
		return counts;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> copy(Map<String, Object> source) {
		Map<String, Object> copy = new HashMap<>(source);
		copy.put("sections", new HashMap<>((Map<String, Object>) source.get("sections")));
		return copy;
	}
}
