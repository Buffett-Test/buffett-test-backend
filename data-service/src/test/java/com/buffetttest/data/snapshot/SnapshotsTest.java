package com.buffetttest.data.snapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class SnapshotsTest {

	static Map<String, Object> obj(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	static Map<String, Object> dart(String id, String rcept, String periodEnd) {
		return obj("sourceId", id, "kind", "DART_REPORT", "versionId", rcept, "rceptNo", rcept, "periodEnd", periodEnd);
	}

	static Map<String, Object> excerpt(String section, String evidenceId, String field, String sourceId, String presence, String... lines) {
		return obj("section", section, "evidenceId", evidenceId, "field", field, "sourceIds", List.of(sourceId),
				"presence", presence, "locations", List.of(), "lines", List.of(lines), "truncated", false);
	}

	// /v1/elements: 3분기보고서(S1)와 직전 사업보고서(S2)
	static Map<String, Object> elements() {
		return obj("companyId", "005930", "baseDate", "20261218",
				"basis", obj("consolidation", "CONSOLIDATED", "currency", "KRW", "amountUnit", "WON"),
				"sources", List.of(dart("S1", "20261114000123", "2026-09-30"), dart("S2", "20260310000456", "2025-12-31")),
				"fieldSources", obj("/sections/coreFinancials/rows/0", List.of("S1"), "/sections/audit", List.of("S2")),
				"sections", obj(
						"coreFinancials", obj("evidenceId", "E01", "sourceIds", List.of("S1", "S2"), "presence", "PRESENT", "rows", List.of()),
						"shareholderReturns", obj("evidenceId", "E03", "sourceIds", List.of("S1"), "presence", "PRESENT", "convertibles", null),
						"audit", obj("evidenceId", "E09", "sourceIds", List.of("S2"), "presence", "PRESENT", "internalControlOpinion", null)),
				"excerpts", List.of(
						excerpt("businessOverview", "E04", null, "S1", "PRESENT", "반도체와 모바일", "디스플레이"),
						excerpt("segments", "E02", null, "S1", "NOT_FOUND"),
						excerpt("segments", "E02", "segmentNotes", "S1", "PRESENT", "DS 부문 영업이익"),
						excerpt("shareholderReturns", "E03", "convertibles", "S1", "PRESENT", "제1회 전환사채 미상환"),
						excerpt("mdna", "E08", null, "S2", "PRESENT", "매출이 증가"),
						excerpt("sanctions", "E11", null, "S1", "NOT_APPLICABLE", "분기보고서에 기재하지 않습니다")),
				"issues", List.of(obj("code", "POST_DEADLINE_CORRECTION", "data", "alotMatter", "rceptNo", "1", "message", "m")));
	}

	// /v1/valuation: 같은 3분기보고서가 S1, KRX가 S2. 기준일 휴장이라 priceDate가 하루 당겨짐
	static Map<String, Object> valuation() {
		return obj("companyId", "005930", "asOf", "2026-12-19T09:00:00+09:00", "priceDate", "2026-12-16",
				"sources", List.of(dart("S1", "20261114000123", "2026-09-30"),
						obj("sourceId", "S2", "kind", "KRX_PRICE", "versionId", "krx-005930-20261216")),
				"fieldSources", obj("/sections/valuation/close", List.of("S2"), "/sections/priceHistory", List.of("S2")),
				"sections", obj(
						"valuation", obj("evidenceId", "E16", "sourceIds", List.of("S1", "S2"), "presence", "PRESENT", "close", 55000),
						"priceHistory", obj("evidenceId", "E17", "sourceIds", List.of("S2"), "presence", "PRESENT")),
				"issues", List.of(obj("code", "POST_DEADLINE_CORRECTION", "data", "alotMatter", "rceptNo", "1", "message", "m")));
	}

	static Map<String, Object> macro(String presence) {
		return obj("asOf", "2026-12-19T09:00:00+09:00",
				"sources", List.of(obj("sourceId", "S1", "kind", "ECOS", "versionId", "ecos-722Y001-abc")),
				"fieldSources", obj("/sections/macroIndicators/items/0", List.of("S1")),
				"sections", obj("macroIndicators", obj("evidenceId", "E18", "sourceIds", List.of("S1"), "presence", presence, "items", List.of())));
	}

	static Map<String, Object> outlook(String presence) {
		return obj("asOf", "2026-12-19T09:00:00+09:00",
				"sources", List.of(obj("sourceId", "S1", "kind", "US_FEDERAL_REGISTER", "versionId", "us_federal_register-abc")),
				"fieldSources", obj("/sections/sectorOutlook/items/0", List.of("S1")),
				"sections", obj("sectorOutlook", obj("evidenceId", "E19", "sourceIds", List.of("S1"), "presence", presence, "sector", "반도체",
						"items", List.of(obj("kind", "US_FEDERAL_REGISTER", "title", "t", "publishedAt", "2026-12-15", "url", "u")))));
	}

	static Map<String, Object> assemble(Map<String, Object> macro) {
		return Snapshots.assemble(elements(), valuation(), List.of(macro), ReportSummarizer.EXCERPTS, "2026-12-19T09:05:12+09:00");
	}

	@SuppressWarnings("unchecked")
	static <T> T at(Map<String, Object> m, String... path) {
		Object v = m;
		for (String k : path) {
			v = ((Map<String, Object>) v).get(k);
		}
		return (T) v;
	}

	@Test
	void 세_응답의_출처를_버전으로_합치고_번호를_다시_매긴다() {
		Map<String, Object> s = assemble(macro("PRESENT"));
		List<Map<String, Object>> sources = at(s, "sources");
		assertEquals(List.of("S1", "S2", "S3", "S4"), sources.stream().map(x -> x.get("sourceId")).toList());
		assertEquals(List.of("20261114000123", "20260310000456", "krx-005930-20261216", "ecos-722Y001-abc"),
				sources.stream().map(x -> x.get("versionId")).toList());
		// valuation의 S1(같은 보고서)은 그대로 S1, S2(KRX)는 S3, macro의 S1(ECOS)은 S4
		assertEquals(List.of("S1", "S3"), at(s, "sections", "valuation", "sourceIds"));
		assertEquals(List.of("S3"), at(s, "fieldSources", "/sections/valuation/close"));
		assertEquals(List.of("S4"), at(s, "sections", "macroIndicators", "sourceIds"));
		assertEquals(List.of("S4"), at(s, "fieldSources", "/sections/macroIndicators/items/0"));
		assertEquals(List.of("S2"), at(s, "fieldSources", "/sections/audit"));
	}

	@Test
	void 업종_동향은_있을_때만_넣고_출처_번호를_이어_매긴다() {
		Map<String, Object> s = Snapshots.assemble(elements(), valuation(), List.of(macro("PRESENT"), outlook("PRESENT")),
				ReportSummarizer.EXCERPTS, "2026-12-19T09:05:12+09:00");
		assertEquals(List.of("S5"), at(s, "sections", "sectorOutlook", "sourceIds"));
		assertEquals(List.of("S5"), at(s, "fieldSources", "/sections/sectorOutlook/items/0"));
		assertEquals("반도체", at(s, "sections", "sectorOutlook", "sector"));
		Map<String, Object> none = Snapshots.assemble(elements(), valuation(), List.of(macro("PRESENT"), outlook("NOT_FOUND")),
				ReportSummarizer.EXCERPTS, "2026-12-19T09:05:12+09:00");
		assertFalse(((Map<?, ?>) none.get("sections")).containsKey("sectorOutlook"));
		assertEquals(4, ((List<?>) none.get("sources")).size());
	}

	@Test
	void 시가를_채운_보유지분_절로_바꾸고_보고서_출처는_한_번만_둔다() {
		Map<String, Object> elements = elements();
		Map<String, Object> sections = at(elements, "sections"), fields = at(elements, "fieldSources");
		sections.put("listedHoldings", obj("evidenceId", "E15", "sourceIds", List.of("S2"), "presence", "PRESENT", "marketValueToMarketCap", null));
		fields.put("/sections/listedHoldings", List.of("S2"));
		Map<String, Object> holdings = obj(
				"sources", List.of(dart("S2", "20260310000456", "2025-12-31"), obj("sourceId", "S3", "kind", "KRX_PRICE", "versionId", "krx-daily-20261216")),
				"fieldSources", obj("/sections/listedHoldings/marketValueTotal", List.of("S2", "S3")),
				"sections", obj("listedHoldings", obj("evidenceId", "E15", "sourceIds", List.of("S2", "S3"), "presence", "PRESENT", "marketValueTotal", 5L)));
		Map<String, Object> s = Snapshots.assemble(elements, valuation(), Arrays.asList(holdings, macro("PRESENT"), null),
				ReportSummarizer.EXCERPTS, "2026-12-19T09:05:12+09:00");
		assertEquals(5L, (Long) at(s, "sections", "listedHoldings", "marketValueTotal"));
		assertEquals(List.of("S2", "S4"), at(s, "sections", "listedHoldings", "sourceIds"));
		assertEquals(List.of("S2", "S4"), at(s, "fieldSources", "/sections/listedHoldings/marketValueTotal"));
		assertEquals(List.of("S2"), at(s, "fieldSources", "/sections/listedHoldings")); // 시가 말고는 보고서만
		assertEquals(5, ((List<?>) s.get("sources")).size());
	}

	@Test
	void 원문_발췌로_서술_절과_보충_필드를_채운다() {
		Map<String, Object> s = assemble(macro("PRESENT"));
		assertEquals(obj("evidenceId", "E04", "sourceIds", List.of("S1"), "presence", "PRESENT", "summary", "반도체와 모바일\n디스플레이"),
				at(s, "sections", "businessOverview"));
		// 부문은 두 발췌 중 하나라도 있으면 PRESENT
		assertEquals("PRESENT", at(s, "sections", "segments", "presence"));
		assertEquals("DS 부문 영업이익", at(s, "sections", "segments", "summary"));
		// 분기보고서의 "기재하지 않음"은 안내 문장 그대로
		assertEquals("NOT_APPLICABLE", at(s, "sections", "sanctions", "presence"));
		assertEquals("분기보고서에 기재하지 않습니다", at(s, "sections", "sanctions", "summary"));
		// ⑧은 발췌한 사업보고서의 기간 끝
		assertEquals("2025-12-31", at(s, "sections", "mdna", "reportPeriodEnd"));
		// ③ 전환사채는 기존 절의 빈 필드에 넣고 그 출처를 연결
		assertEquals("제1회 전환사채 미상환", at(s, "sections", "shareholderReturns", "convertibles"));
		assertEquals(List.of("S1"), at(s, "fieldSources", "/sections/shareholderReturns/convertibles"));
		assertFalse(s.containsKey("excerpts"));
		assertFalse(s.containsKey("baseDate"));
	}

	@Test
	void 최상위는_버전_2이고_ID는_본문_해시다() {
		Map<String, Object> s = assemble(macro("PRESENT"));
		assertEquals(2, s.get("schemaVersion"));
		assertEquals("005930", s.get("companyId"));
		assertEquals("2026-12-19T09:00:00+09:00", s.get("asOf"));
		assertEquals("2026-12-16", s.get("priceDate"));
		assertEquals("2026-12-19T09:05:12+09:00", s.get("createdAt"));
		assertEquals(SnapshotId.of(s), s.get("snapshotId"));
		// 두 응답에 같은 issue가 있으면 한 번만
		assertEquals(1, ((List<?>) s.get("issues")).size());
		// 생성 시각이 달라도 같은 ID
		assertEquals(s.get("snapshotId"),
				Snapshots.assemble(elements(), valuation(), List.of(macro("PRESENT")), ReportSummarizer.EXCERPTS, "2026-12-19T09:30:00+09:00").get("snapshotId"));
	}

	@Test
	void 거시_지표를_찾지_못하면_선택_절과_그_출처를_뺀다() {
		Map<String, Object> s = assemble(macro("NOT_FOUND"));
		assertFalse(((Map<?, ?>) s.get("sections")).containsKey("macroIndicators"));
		assertFalse(((Map<?, ?>) s.get("fieldSources")).containsKey("/sections/macroIndicators/items/0"));
		assertEquals(3, ((List<?>) s.get("sources")).size());
		assertNotEquals(assemble(macro("PRESENT")).get("snapshotId"), s.get("snapshotId"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void 원문_보충은_API가_준_값을_덮어쓰지_않는다() {
		Map<String, Object> e = elements();
		Map<String, Object> returns = (Map<String, Object>) ((Map<String, Object>) e.get("sections")).get("shareholderReturns");
		returns.put("convertibles", "API 값");

		Map<String, Object> s = Snapshots.assemble(e, valuation(), List.of(), ReportSummarizer.EXCERPTS, "2026-12-19T09:05:12+09:00");

		Map<?, ?> merged = (Map<?, ?>) ((Map<?, ?>) s.get("sections")).get("shareholderReturns");
		assertEquals("API 값", merged.get("convertibles"));
		assertFalse(((Map<?, ?>) s.get("fieldSources")).containsKey("/sections/shareholderReturns/convertibles"));
	}

	@Test
	void 입력_맵을_바꾸지_않는다() {
		Map<String, Object> e = elements();
		String before = SnapshotId.canonical(new ArrayList<>(List.of(e)));
		Snapshots.assemble(e, valuation(), List.of(macro("PRESENT")), ReportSummarizer.EXCERPTS, "2026-12-19T09:05:12+09:00");
		assertEquals(before, SnapshotId.canonical(new ArrayList<>(List.of(e))));
	}
}
