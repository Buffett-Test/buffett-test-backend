package com.buffetttest.data.outlook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class SectorOutlookTest {

	static final JsonMapper JSON = JsonMapper.builder().build();
	static final OffsetDateTime AS_OF = OffsetDateTime.parse("2026-12-19T09:00:00+09:00");

	static JsonNode json(String s) {
		return JSON.readTree(s);
	}

	@Test
	void 기간은_asOf_직전_7일이고_asOf_전에_공개된_것만() {
		SectorOutlook.Window w = new SectorOutlook.Window(AS_OF);
		assertEquals("2026-12-12", w.from());
		assertEquals("2026-12-18", w.to());
		assertTrue(w.has("2026-12-12"));
		assertTrue(w.has("2026-12-18"));
		assertEquals(false, w.has("2026-12-19")); // 마감 당일 관보는 마감 뒤에 나온다
		assertEquals(false, w.has("2026-12-11"));
		assertTrue(w.has("2026-12-19T08:59:59+09:00"));
		assertEquals(false, w.has("2026-12-19T09:00:00+09:00"));
		assertEquals(false, w.has("2026-12-12T08:59:59+09:00"));
	}

	@Test
	void 연방관보는_제목_초록_공개일_링크() {
		JsonNode body = json("""
				{"results": [
				  {"title": "Implementation of Certain Controls on Critical Quantum and Semiconductor Technologies",
				   "abstract": "BIS is amending the EAR ...", "publication_date": "2026-12-15",
				   "html_url": "https://www.federalregister.gov/documents/2026/12/15/x"},
				  {"title": "Old rule", "abstract": null, "publication_date": "2026-12-01", "html_url": "https://www.federalregister.gov/old"}
				]}""");
		assertEquals(List.of(Map.of("kind", "US_FEDERAL_REGISTER",
				"title", "Implementation of Certain Controls on Critical Quantum and Semiconductor Technologies",
				"summary", "BIS is amending the EAR ...", "publishedAt", "2026-12-15",
				"url", "https://www.federalregister.gov/documents/2026/12/15/x")),
				SectorOutlook.register(body, new SectorOutlook.Window(AS_OF), null));
	}

	@Test
	void 검색어는_제목이나_초록에_있어야_하고_의례성_대통령_문서는_뺀다() {
		JsonNode body = json("""
				{"results": [
				  {"title": "Certain DRAM Devices; Institution of Investigation", "abstract": "semiconductor memory", "publication_date": "2026-12-15", "html_url": "a"},
				  {"title": "Improving Wage Protections", "abstract": "Department of Labor rule", "publication_date": "2026-12-15", "html_url": "b"},
				  {"title": "National Pearl Harbor Remembrance Day, 2026", "abstract": null, "publication_date": "2026-12-15", "html_url": "c"},
				  {"title": "Granting Pardon to Joe Louis", "abstract": null, "publication_date": "2026-12-15", "html_url": "d"},
				  {"title": "Adjusting Imports of Semiconductors Into the United States", "abstract": null, "publication_date": "2026-12-15", "html_url": "e"}
				]}""");
		SectorOutlook.Window w = new SectorOutlook.Window(AS_OF);
		assertEquals(List.of("a", "e"), SectorOutlook.register(body, w, "semiconductor").stream().map(i -> i.get("url")).toList());
		assertEquals(List.of("a", "b", "e"), SectorOutlook.register(body, w, null).stream().map(i -> i.get("url")).toList());
	}

	@Test
	void 공시는_8K의_실적_발표와_수시_공시만() {
		JsonNode body = json("""
				{"name": "NVIDIA CORP", "filings": {"recent": {
				  "accessionNumber": ["0001045810-26-000200", "0001045810-26-000199", "0001045810-26-000150", "0001045810-26-000100"],
				  "form": ["8-K", "8-K", "10-Q", "8-K"],
				  "items": ["5.02", "2.02,9.01", "", "2.02,9.01"],
				  "acceptanceDateTime": ["2026-12-17T21:00:00.000Z", "2026-12-16T21:20:00.000Z", "2026-12-15T21:00:00.000Z", "2026-11-17T21:20:00.000Z"],
				  "primaryDocument": ["a.htm", "nvda-20261216.htm", "q.htm", "old.htm"]
				}}}""");
		assertEquals(List.of(Map.of("kind", "SEC_FILING", "title", "NVIDIA CORP 8-K: 실적 발표(2.02)", "publishedAt", "2026-12-17T06:20:00+09:00",
				"url", "https://www.sec.gov/Archives/edgar/data/1045810/000104581026000199/nvda-20261216.htm",
				"folder", "https://www.sec.gov/Archives/edgar/data/1045810/000104581026000199/")),
				SectorOutlook.filings(body, "1045810", new SectorOutlook.Window(AS_OF)));
	}

	@Test
	void 공시_첨부_보도자료는_ex99나_보도자료_이름의_파일() {
		JsonNode index = json("""
				{"directory": {"item": [{"name": "nvda-20261216.htm"}, {"name": "R1.htm"}, {"name": "nvda-20261216xex991.htm"}]}}""");
		assertEquals("nvda-20261216xex991.htm", SectorOutlook.exhibit(index, "nvda-20261216.htm"));
		JsonNode nvda = json("""
				{"directory": {"item": [{"name": "0001045810-26-000088-index.html"}, {"name": "nvda-20261117.htm"}, {"name": "q3fy27cfocommentary.htm"},
				  {"name": "q3fy27pr.htm"}, {"name": "R1.htm"}, {"name": "supplementalfinancialinfor.htm"}]}}""");
		assertEquals("q3fy27pr.htm", SectorOutlook.exhibit(nvda, "nvda-20261117.htm"));
		assertNull(SectorOutlook.exhibit(json("{\"directory\": {\"item\": [{\"name\": \"a.htm\"}, {\"name\": \"R2.htm\"}]}}"), "a.htm"));
	}

	@Test
	void 발췌는_태그와_스크립트를_지우고_길이를_자른다() {
		String html = "<html><style>p{}</style><script>x()</script><p>Revenue&nbsp;of $57.0&#160;billion,</p>\n<p>up 62% &amp; record</p></html>";
		assertEquals("Revenue of $57.0 billion, up 62% & record", SectorOutlook.text(html, 100));
		assertEquals("Revenue of", SectorOutlook.text(html, 10));
		assertEquals("• Revenue — Nov. 17, 2026 ’", SectorOutlook.text("&#8226; Revenue &#8212; Nov. 17, 2026 &#x2019;", 100));
		assertEquals("$57.0", SectorOutlook.text("&#36;57.0", 100));
	}

	@Test
	void 국방부_RSS는_지정학_키워드가_든_기사만() {
		String xml = """
				<?xml version="1.0" encoding="utf-8"?>
				<rss version="2.0"><channel>
				<item><title>U.S. Strikes Iran-Backed Militia</title><link>https://www.defense.gov/a</link>
				  <description><![CDATA[<p>Forces struck targets.</p>]]></description><pubDate>Thu, 17 Dec 2026 15:00:00 GMT</pubDate></item>
				<item><title>Chemical Soldiers Train</title><link>https://www.defense.gov/b</link>
				  <description>Training story.</description><pubDate>Thu, 17 Dec 2026 15:00:00 GMT</pubDate></item>
				<item><title>China drills near Taiwan</title><link>https://www.defense.gov/c</link>
				  <description>Old.</description><pubDate>Fri, 04 Dec 2026 15:00:00 GMT</pubDate></item>
				<item><title>Russia talks</title><link>https://www.defense.gov/d</link>
				  <description>After the deadline.</description><pubDate>Sat, 19 Dec 2026 00:30:00 GMT</pubDate></item>
				<item><title>Chinatown parade</title><link>https://www.defense.gov/e</link>
				  <description>Not a whole word.</description><pubDate>Thu, 17 Dec 2026 15:00:00 GMT</pubDate></item>
				</channel></rss>""";
		assertEquals(List.of(Map.of("kind", "US_DOD_NEWS", "title", "U.S. Strikes Iran-Backed Militia", "summary", "Forces struck targets.",
				"publishedAt", "2026-12-18T00:00:00+09:00", "url", "https://www.defense.gov/a")),
				SectorOutlook.rss(xml, SectorOutlook.GEO, new SectorOutlook.Window(AS_OF)));
	}

	@Test
	void 유가는_계열마다_최신_주와_전주_대비() {
		JsonNode body = json("""
				{"response": {"data": [
				  {"period": "2026-12-18", "series": "RWTC", "value": 99},
				  {"period": "2026-12-11", "series": "RWTC", "value": 70.0},
				  {"period": "2026-12-04", "series": "RWTC", "value": 72.0},
				  {"period": "2026-12-11", "series": "RBRTE", "value": "74.5"},
				  {"period": "2026-12-04", "series": "RBRTE", "value": "74.5"}
				]}}""");
		assertEquals(List.of(
				Map.of("kind", "EIA_PRICE", "title", "WTI 현물 주간 평균 70.0달러/배럴 (전주 대비 -2.8%)", "publishedAt", "2026-12-11",
						"url", "https://www.eia.gov/dnav/pet/pet_pri_spt_s1_w.htm"),
				Map.of("kind", "EIA_PRICE", "title", "브렌트 현물 주간 평균 74.5달러/배럴 (전주 대비 0.0%)", "publishedAt", "2026-12-11",
						"url", "https://www.eia.gov/dnav/pet/pet_pri_spt_s1_w.htm")),
				SectorOutlook.oil(body, new SectorOutlook.Window(AS_OF)));
	}

	@Test
	void 같은_문서는_하나만_남기고_최신순() {
		Map<String, Object> wti = SectorOutlook.item("EIA_PRICE", "WTI", null, "2026-12-11", "https://www.eia.gov/x");
		Map<String, Object> brent = SectorOutlook.item("EIA_PRICE", "브렌트", null, "2026-12-11", "https://www.eia.gov/x");
		Map<String, Object> rule = SectorOutlook.item("US_FEDERAL_REGISTER", "rule", null, "2026-12-15", "https://fr/1");
		Map<String, Object> again = SectorOutlook.item("US_FEDERAL_REGISTER", "rule", null, "2026-12-15", "https://fr/1");
		assertEquals(List.of(rule, wti, brent), SectorOutlook.merge(List.of(wti, rule, brent, again)));
	}

	static String ecos(String... timeValue) {
		StringBuilder rows = new StringBuilder();
		for (int i = 0; i < timeValue.length; i += 2) {
			rows.append(i == 0 ? "" : ",").append("{\"ITEM_NAME2\": \"전자·영상·통신장비\", \"TIME\": \"").append(timeValue[i])
					.append("\", \"DATA_VALUE\": \"").append(timeValue[i + 1]).append("\"}");
		}
		return "{\"StatisticSearch\": {\"row\": [" + rows + "]}}";
	}

	@Test
	void 업종_BSI는_마감_전에_발표된_달까지_전월과_비교한다() {
		// 11월 조사(11월 실적·12월 전망)는 11월 말 발표 → 12/19 마감에 쓴다. 12월 실적은 12월 말 발표라 뺀다
		SectorOutlook.Window w = new SectorOutlook.Window(AS_OF);
		assertEquals(List.of(SectorOutlook.item("ECOS_BSI", "한국은행 업종별 BSI 전자·영상·통신장비 2026-11 업황 실적 85 (전월 대비 -11)", null,
				"2026-11-30", SectorOutlook.ECOS_PAGE)), SectorOutlook.bsi(json(ecos("202609", "90", "202610", "96", "202611", "85", "202612", "70")), w, false));
		assertEquals(List.of(SectorOutlook.item("ECOS_BSI", "한국은행 업종별 BSI 전자·영상·통신장비 2026-12 업황 전망 86 (전월 대비 +1)", null,
				"2026-11-30", SectorOutlook.ECOS_PAGE)), SectorOutlook.bsi(json(ecos("202610", "96", "202611", "85", "202612", "86", "202701", "99")), w, true));
		assertEquals(List.of(), SectorOutlook.bsi(json("{\"RESULT\": {\"CODE\": \"INFO-200\"}}"), w, false));
		assertThrows(IllegalStateException.class, () -> SectorOutlook.bsi(json("{\"RESULT\": {\"CODE\": \"ERROR-100\"}}"), w, false));
	}

	@Test
	void 업종_BSI_대응() {
		assertEquals("C2600", SectorOutlook.bsiIndustry("반도체"));
		assertEquals("J5800", SectorOutlook.bsiIndustry("게임"));
		assertNull(SectorOutlook.bsiIndustry("은행"));
		assertNull(SectorOutlook.bsiIndustry(null));
		assertTrue(SectorOutlook.sectors().contains("음식료·담배"), "BSI만 있는 섹터도 미리 받아 둔다");
	}

	static String news(String title, String kogl, String approved) {
		return "<NewsItem><ApproveDate>" + approved + "</ApproveDate><Title>" + title + "</Title><SubTitle1>부제</SubTitle1><SubTitle2></SubTitle2>"
				+ "<SubTitle3></SubTitle3><DataContents><![CDATA[<p>본문 &amp; 내용</p>]]></DataContents><MinisterCode>산업통상부</MinisterCode>"
				+ "<OriginalUrl>https://www.korea.kr/" + title.length() + "</OriginalUrl><KoglType>" + kogl + "</KoglType></NewsItem>";
	}

	@Test
	void 정책뉴스는_섹터_검색어나_공통_검색어가_제목에_있고_공공누리_1유형인_것만() {
		String xml = "<response><header><resultCode>0</resultCode></header><body>"
				+ news("HBM 반도체 수출 사상 최대", "1", "12/17/2026 17:24:00") + news("주택연금 제도 개선", "1", "12/17/2026 10:00:00")
				+ news("반도체 특화단지 지정", "4", "12/16/2026 10:00:00") + news("미국 관세 대응 회의", "1", "12/15/2026 09:00:00")
				+ news("반도체 지원 확대", "1", "12/19/2026 10:00:00") + "</body></response>";
		List<Map<String, Object>> got = SectorOutlook.policyNews(xml, SectorOutlook.newsKeywords("반도체"), new SectorOutlook.Window(AS_OF));
		assertEquals(List.of("HBM 반도체 수출 사상 최대", "미국 관세 대응 회의"), got.stream().map(i -> i.get("title")).toList());
		assertEquals(SectorOutlook.item("KR_POLICY_NEWS", "HBM 반도체 수출 사상 최대", "[산업통상부] 부제 본문 & 내용", "2026-12-17T17:24:00+09:00",
				"https://www.korea.kr/16"), got.get(0));
		assertEquals(List.of(List.of("20261212", "20261214"), List.of("20261215", "20261217"), List.of("20261218", "20261218")),
				SectorOutlook.newsChunks(new SectorOutlook.Window(AS_OF)));
	}

	static String tenDay(String mon, String dt, String car, String parts) {
		return "<item><itemUsdAmt03>  " + car + "</itemUsdAmt03><itemUsdAmt07>" + parts + "</itemUsdAmt07><priodDt>" + dt + "</priodDt><priodMon>" + mon
				+ "</priodMon></item>";
	}

	@Test
	void 열흘_단위_수출은_마감_전에_공개된_최신_구간을_전년_같은_구간과_비교한다() {
		String xml = "<response><header><resultCode>00</resultCode></header><body><items>" + tenDay("202512", "01~10", "1,000,000", "400,000")
				+ tenDay("202612", "01~10", "1,210,000", "380,000") + tenDay("202612", "01~20", "9,999,999", "9,999,999") + "</items></body></response>";
		assertEquals(List.of(
				SectorOutlook.item("KR_CUSTOMS_EXPORT", "관세청 승용차 수출 2026-12 1~10일 12.1억 달러 (전년 같은 기간 대비 +21.0%)", null, "2026-12-10",
						SectorOutlook.CUSTOMS_PAGE),
				SectorOutlook.item("KR_CUSTOMS_EXPORT", "관세청 자동차부품 수출 2026-12 1~10일 3.8억 달러 (전년 같은 기간 대비 -5.0%)", null, "2026-12-10",
						SectorOutlook.CUSTOMS_PAGE)),
				SectorOutlook.tenDayExports(xml, SectorOutlook.tenDayFields("자동차·부품"), new SectorOutlook.Window(AS_OF)));
		assertEquals(List.of(), SectorOutlook.tenDayFields("은행"));
	}

	@Test
	void 품목별_월간_수출은_공개된_최신_달을_전년_같은_달과_비교한다() {
		SectorOutlook.Window w = new SectorOutlook.Window(AS_OF);
		assertEquals("202611", SectorOutlook.hsMonth(w), "11월 확정치는 12월 15일 무렵 공개");
		String now = "<response><header><resultCode>00</resultCode></header><body><items><item><expDlr>600000000</expDlr><year>2026.11</year></item>"
				+ "<item><expDlr>220000000</expDlr><year>2026.11</year></item><item><expDlr>820000000</expDlr><year>총계</year></item></items></body></response>";
		String before = "<response><header><resultCode>00</resultCode></header><body><items><item><expDlr>1000000000</expDlr><year>2025.11</year></item>"
				+ "</items></body></response>";
		assertEquals(List.of(SectorOutlook.item("KR_CUSTOMS_EXPORT", "관세청 리튬이온 축전지(HS 850760) 수출 2026-11 8.2억 달러 (전년 같은 달 대비 -18.0%)",
				null, "2026-12-15", SectorOutlook.CUSTOMS_PAGE)), SectorOutlook.hsExport(now, before, "리튬이온 축전지", "850760", "202611"));
		assertEquals(List.of(java.util.Map.entry("850760", "리튬이온 축전지")), SectorOutlook.hsCodes("2차전지"));
	}

	@Test
	void 섹터_주제는_공통_주제를_함께_본다() {
		assertTrue(SectorOutlook.topic("반도체").registerTerms().contains("semiconductor"));
		assertTrue(SectorOutlook.topic("반도체").ciks().contains("1045810"));
		assertEquals(List.of(), SectorOutlook.topic("음식료·담배").ciks());
		assertEquals(List.of(), SectorOutlook.topic(null).registerTerms());
	}
}
