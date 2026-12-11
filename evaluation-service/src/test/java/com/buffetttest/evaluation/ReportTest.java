package com.buffetttest.evaluation;

import static com.buffetttest.evaluation.SmallResultCheckTest.BATCH;
import static com.buffetttest.evaluation.SmallResultCheckTest.SNAPSHOT_ID;
import static com.buffetttest.evaluation.SmallResultCheckTest.ref;
import static com.buffetttest.evaluation.SmallResultCheckTest.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import com.buffetttest.evaluation.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.EvaluationBatch.SelectionEntry;

/** B03-03: report tokens, the frozen user-facing body and the lookup endpoint. */
class ReportTest {

	static final String KEY = Base64.getEncoder().encodeToString("fixture-report-key-of-32-bytes!!".getBytes());
	private static final String SAMSUNG = "005930";
	private static final String ROW = "/sections/coreFinancials/rows/3";
	private static final OffsetDateTime CUTOFF = OffsetDateTime.parse("2026-12-07T09:00:00+09:00");

	// --- tokens ---

	@Test
	void aTokenIsTheSameForTheSameReportAndUnguessableWithoutTheKey() {
		ReportTokens tokens = new ReportTokens(KEY);
		String token = tokens.token("RPT-1");
		assertEquals(token, tokens.token("RPT-1"));
		assertTrue(ReportTokens.wellFormed(token), token);
		assertNotEquals(token, tokens.token("RPT-2"));
		String otherKey = Base64.getEncoder().encodeToString("another-report-key-of-32-bytes!!".getBytes());
		assertNotEquals(token, new ReportTokens(otherKey).token("RPT-1"));
		assertEquals(32, ReportTokens.hash(token).length);
	}

	@Test
	void theKeyMustBeLongEnoughAndIsOptionalForLookupOnly() {
		assertThrows(IllegalArgumentException.class, () -> new ReportTokens(Base64.getEncoder().encodeToString(new byte[16])));
		assertThrows(IllegalArgumentException.class, () -> new ReportTokens("not base64 !"));
		ReportTokens none = new ReportTokens("");
		assertFalse(none.canIssue());
		assertThrows(IllegalStateException.class, () -> none.token("RPT-1"));
	}

	@Test
	void malformedTokensAreRejectedBeforeLookup() {
		for (String token : new String[] {null, "", "short", "a".repeat(42), "a".repeat(44), "a".repeat(42) + "=",
				"a".repeat(42) + "/", "../" + "a".repeat(40)}) {
			assertFalse(ReportTokens.wellFormed(token), String.valueOf(token));
		}
	}

	// --- body ---

	@Test
	void theBodyCarriesTheCandidateExplanationEvidenceMetricsAndSourcesOnly() {
		Map<String, Object> body = ReportBody.build("2026-W49", largeResult(), request(),
				id -> SmallResultCheckTest.snapshot(SAMSUNG), Map.of(SAMSUNG, "삼성전자"));

		assertEquals(List.of("batchId", "selectionId", "asOf", "summary", "candidates"), List.copyOf(body.keySet()));
		assertEquals("2026-12-05T09:00:00+09:00", body.get("asOf"));
		List<?> candidates = (List<?>) body.get("candidates");
		assertEquals(1, candidates.size(), "a company that was not selected does not appear");
		Map<?, ?> candidate = (Map<?, ?>) candidates.getFirst();
		assertEquals("삼성전자", candidate.get("name"));
		assertEquals("수익성 유지 [005930/E01]", candidate.get("selectionReason"));
		assertEquals(List.of("method", "priceRationale", "assumptionImpact", "businessAndEarnings", "financesAndCashFlow",
				"hypothesis", "counterEvidence", "nextChecks", "withdrawalConditions"),
				List.copyOf(((Map<?, ?>) candidate.get("evaluation")).keySet()));
		assertEquals(4, ((List<?>) candidate.get("metrics")).size());
		Map<?, ?> evidence = (Map<?, ?>) ((List<?>) candidate.get("evidence")).getFirst();
		assertEquals(List.of("S2"), evidence.get("sourceIds"));
		Map<?, ?> source = (Map<?, ?>) ((List<?>) candidate.get("sources")).getFirst();
		assertEquals("S2", source.get("sourceId"));
		assertEquals("https://dart.fss.or.kr/dsaf001/main.do?rcpNo=20260310002820", source.get("url"));
		assertEquals("2026-03-11T00:00:00+09:00", source.get("availableBy"));
		assertEquals(1, ((List<?>) candidate.get("sources")).size(), "only the cited sources");

		String text = JsonMapper.builder().build().writeValueAsString(body);
		for (String internal : List.of("valueRange", "conditionalOutlook", "priceAttractiveness", "comparability",
				"timeStatus", "conditionChecks", "verdicts", "notCompared", "counts", "publishable", "run", "model",
				"usage", "references", "path", "recordRef", "versionId", "evaluationId", "snapshotId", "내부 가치 범위",
				"000660", "boundary")) {
			assertFalse(text.contains(internal), internal + " leaked: " + text);
		}
	}

	@Test
	void aCandidateWithoutAVerifiedDocumentCannotBeReported() {
		var request = BATCH.selectionRequest("SEL-1", List.of(
				new SelectionEntry(SAMSUNG, "EV-1", SNAPSHOT_ID, RunStatus.COMPLETED, null, "근거 불일치")));
		assertThrows(IllegalArgumentException.class, () -> ReportBody.build("2026-W49", largeResult(), request,
				id -> SmallResultCheckTest.snapshot(SAMSUNG), Map.of()));
	}

	// --- service rules that do not need the database ---

	@Test
	void onlyAVerifiedPublishableSelectionGetsAReport() {
		var store = mock(EvaluationBatchStore.class);
		var reports = mock(ReportStore.class);
		var service = new ReportService(store, reports, mock(EvaluationClients.class), new ReportTokens(KEY),
				"https://buffett.example/", Clock.fixed(Instant.parse("2026-12-07T00:00:00Z"), ZoneOffset.UTC));
		when(store.currentSelectionRecordedBy("2026-W49", CUTOFF)).thenReturn(Optional.empty());
		assertThrows(IllegalStateException.class, () -> service.issue("2026-W49", CUTOFF));
		for (Boolean flag : new Boolean[] {false, null}) {
			when(store.currentSelectionRecordedBy("2026-W49", CUTOFF)).thenReturn(Optional.of(
					new EvaluationBatchStore.RecordedSelection("SEL-1", largeResult(), CUTOFF, flag, false)));
			assertThrows(IllegalStateException.class, () -> service.issue("2026-W49", CUTOFF));
		}
		verify(reports, never()).insert(any(), any(), any(), any(), any(), any());

		var unconfigured = new ReportService(store, reports, mock(EvaluationClients.class), new ReportTokens(""),
				"https://buffett.example", Clock.systemUTC());
		assertThrows(IllegalStateException.class, () -> unconfigured.issue("2026-W49", CUTOFF));
		assertThrows(IllegalArgumentException.class, () -> service.revoke("RPT-1", " "));
		assertTrue(service.lookup("bad token").isEmpty());
		verify(reports, never()).liveBody(any());
	}

	@Test
	void aNormalZeroWeekGetsALinkFreeNoticeAndEveryOtherResultIsHeld() {
		var store = mock(EvaluationBatchStore.class);
		var reports = mock(ReportStore.class);
		var service = new ReportService(store, reports, mock(EvaluationClients.class), new ReportTokens(KEY),
				"https://buffett.example", Clock.systemUTC());
		Map<String, Object> zero = Map.of("selectionId", "SEL-0", "meta", Map.of("asOf", "2026-12-05T09:00:00+09:00"));
		when(store.currentSelectionRecordedBy("2026-W49", CUTOFF)).thenReturn(Optional.of(
				new EvaluationBatchStore.RecordedSelection("SEL-0", zero, CUTOFF, false, true)));
		assertEquals(Map.of("selectionId", "SEL-0", "kind", "NO_CANDIDATES", "asOf", "2026-12-05T09:00:00+09:00",
				"candidates", List.of()), withoutNull(service.publication("2026-W49", CUTOFF).orElseThrow()));
		assertTrue(service.publication("2026-W49", CUTOFF).orElseThrow().containsKey("reportUrl"));

		for (var held : List.of(new EvaluationBatchStore.RecordedSelection("SEL-0", zero, CUTOFF, false, false),
				new EvaluationBatchStore.RecordedSelection("SEL-0", zero, CUTOFF, null, null))) {
			when(store.currentSelectionRecordedBy("2026-W49", CUTOFF)).thenReturn(Optional.of(held));
			assertTrue(service.publication("2026-W49", CUTOFF).isEmpty());
		}
		when(store.currentSelectionRecordedBy("2026-W49", CUTOFF)).thenReturn(Optional.empty());
		assertTrue(service.publication("2026-W49", CUTOFF).isEmpty());
		verify(reports, never()).insert(any(), any(), any(), any(), any(), any());
	}

	private static Map<String, Object> withoutNull(Map<String, Object> map) {
		Map<String, Object> copy = new HashMap<>(map);
		copy.values().removeIf(java.util.Objects::isNull);
		return copy;
	}

	// --- endpoint ---

	@Test
	void malformedUnknownAndRevokedTokensGetTheSameNotFoundAndNothingIsCachedOrIndexed() {
		var service = mock(ReportService.class);
		String live = new ReportTokens(KEY).token("RPT-live");
		when(service.lookup(any())).thenReturn(Optional.empty());
		when(service.lookup(live)).thenReturn(Optional.of(Map.of("selectionId", "SEL-1")));
		var controller = new ReportController(service);

		var ok = controller.report(live);
		assertEquals(200, ok.getStatusCode().value());
		assertEquals(Map.of("selectionId", "SEL-1"), ok.getBody());
		List<Object> notFound = new ArrayList<>();
		for (String token : List.of("bad", new ReportTokens(KEY).token("RPT-unknown"))) {
			var response = controller.report(token);
			notFound.add(List.of(response.getStatusCode().value(), response.getBody()));
		}
		assertEquals(List.of(List.of(404, Map.of("error", "REPORT_NOT_FOUND")), List.of(404, Map.of("error", "REPORT_NOT_FOUND"))),
				notFound);
		for (var response : List.of(ok, controller.report("bad"))) {
			assertEquals("no-store", response.getHeaders().getCacheControl());
			assertEquals("noindex, nofollow", response.getHeaders().getFirst("X-Robots-Tag"));
			assertEquals("no-referrer", response.getHeaders().getFirst("Referrer-Policy"));
		}
	}

	// --- fixtures ---

	/** A verified Small document with fields that must not reach a reader. */
	static Map<String, Object> smallDocument(String companyId) {
		Map<String, Object> document = result(companyId, "EV-1", SNAPSHOT_ID, ref("S2", ROW + "/netIncomeControlling"));
		document.put("valuation", Map.of("priceAttractiveness", "ATTRACTIVE", "method", "PER 비교",
				"priceRationale", "가격 근거 [E01]", "assumptionImpact", "가정 영향",
				"valueRange", Map.of("low", 1, "high", 2, "note", "내부 가치 범위")));
		Map<String, Object> thesis = new HashMap<>(Map.of("businessAndEarnings", "사업 [E01]", "financesAndCashFlow", "재무",
				"hypothesis", "가설", "counterEvidence", "반대 근거", "nextChecks", "확인", "withdrawalConditions", "철회 조건"));
		thesis.put("conditionalOutlook", "예상 수익률 30%");
		document.put("thesis", thesis);
		document.put("evidence", List.of(Map.of("id", "E01", "source", "S2 사업보고서", "availability", "2026-03-11",
				"periodUnit", "FY2025 / 원", "excerpt", "지배주주 순이익 44조원", "references",
				List.of(ref("S2", ROW + "/netIncomeControlling")))));
		document.put("run", Map.of("model", "fake", "usage", Map.of("inputTokens", 1)));
		return document;
	}

	static Map<String, Object> request() {
		return BATCH.selectionRequest("SEL-1", List.of(
				new SelectionEntry(SAMSUNG, "EV-1", SNAPSHOT_ID, RunStatus.COMPLETED, smallDocument(SAMSUNG), null),
				new SelectionEntry("000660", null, null, RunStatus.NOT_EVALUATED, null, null)));
	}

	static Map<String, Object> largeResult() {
		Map<String, Object> result = new HashMap<>();
		result.put("selectionId", "SEL-1");
		result.put("summaryReason", "한 곳을 관찰 후보로 선정");
		result.put("boundary", "경계 문구");
		result.put("publishable", true);
		result.put("counts", Map.of("total", 2));
		result.put("candidates", List.of(Map.of("companyId", SAMSUNG, "evaluationId", "EV-1",
				"selectionReason", "수익성 유지 [005930/E01]", "priceBasis", "가격 부담 낮음 [005930/E01]",
				"businessBasis", "사업", "keyRisks", "위험", "nextChecks", "확인", "shareSummary", "요약")));
		result.put("verdicts", List.of(Map.of("companyId", SAMSUNG, "verdict", "CANDIDATE")));
		result.put("notCompared", List.of(Map.of("companyId", "000660", "status", "NOT_EVALUATED")));
		return result;
	}
}
