package com.buffetttest.data.dart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import com.buffetttest.data.dart.Reports.Period;


class ElementsTest {

	@Test
	void 보유_수량은_지분율로_단위를_검산한다() {
		BigDecimal own = new BigDecimal("0.237");
		assertEquals(17_693_000L, ListedHoldings.shares(17_693_000L, own, 74_693_696L)); // 주 단위 (삼성전기)
		assertEquals(17_693_000L, ListedHoldings.shares(17_693L, own, 74_693_696L)); // 천 주 단위
		assertNull(ListedHoldings.shares(5L, own, 74_693_696L)); // 어느 쪽도 맞지 않음
	}

	@Test
	void 배당은_보통주_원_단위와_소수_비율() {
		List<Map<String, String>> rows = List.of(
				Map.of("se", "주당 현금배당금(원)", "stock_knd", "보통주", "thstrm", "1,083", "frmtrm", "1,444", "lwfr", "1,444"),
				Map.of("se", "주당 현금배당금(원)", "stock_knd", "우선주", "thstrm", "1,084", "frmtrm", "1,445", "lwfr", "1,445"),
				Map.of("se", "현금배당금총액(백만원)", "stock_knd", "-", "thstrm", "7,358,000", "frmtrm", "9,809,438", "lwfr", "-"),
				Map.of("se", "(연결)현금배당성향(%)", "stock_knd", "-", "thstrm", "26.5", "frmtrm", "29.2", "lwfr", "-"));
		var d = ShareholderReturns.dividends(new Period(2026, 9), rows);
		assertEquals("2026Q3", d.get(0).get("period"));
		assertEquals("CUMULATIVE", d.get(0).get("periodType"));
		assertEquals(1083L, d.get(0).get("perShare"));
		assertEquals(9_809_438_000_000L, d.get(1).get("total"));
		assertEquals(new BigDecimal("0.292"), d.get(1).get("payoutRatio"));
		assertNull(d.get(2).get("total"));
	}

	private static Map<String, String> acc(String sj, String id, String nm, String th, String add, String fr, String frAdd) {
		return Map.of("sj_div", sj, "account_id", id, "account_nm", nm, "thstrm_amount", th, "thstrm_add_amount", add,
				"frmtrm_amount", fr, "frmtrm_add_amount", frAdd);
	}

	@Test
	void 차입금은_바로_아래_하위_행들의_합과_같은_상위_행을_두_번_더하지_않는다() {
		// 미래에셋생명: 차입부채 2,992억 바로 아래에 같은 금액의 사채가 하위 행으로 붙어 있다
		var parent = List.of(
				acc("BS", "ifrs-full_Borrowings", "차입부채", "300", "", "", ""),
				acc("BS", "ifrs-full_BondsIssued", "사채", "300", "", "", ""),
				acc("BS", "ifrs-full_DeferredTaxLiabilities", "이연법인세부채", "7", "", "", ""));
		assertEquals(300L, new Statement(parent).borrowings("thstrm_amount"));
		var split = List.of(
				acc("BS", "-표준계정코드 미사용-", "차입금", "100", "", "", ""),
				acc("BS", "-표준계정코드 미사용-", "단기차입금", "60", "", "", ""), // 아래 두 행 합(40+20)과 같아도 단기 행은 상위로 보지 않음
				acc("BS", "-표준계정코드 미사용-", "유동성장기차입금", "40", "", "", ""),
				acc("BS", "-표준계정코드 미사용-", "사채", "20", "", "", ""));
		assertEquals(120L, new Statement(split).borrowings("thstrm_amount"));
		// 유동·비유동 금액이 우연히 같아도 사이에 다른 행이 있으면 둘 다 더한다(테스)
		var apart = List.of(
				acc("BS", "-표준계정코드 미사용-", "유동성장기차입금", "50", "", "", ""),
				acc("BS", "ifrs-full_LeaseLiabilities", "리스부채", "9", "", "", ""),
				acc("BS", "-표준계정코드 미사용-", "장기차입금", "50", "", "", ""));
		assertEquals(100L, new Statement(apart).borrowings("thstrm_amount"));
		// 나란히 있는 형제 행은 금액이 달라서 모두 더한다
		var siblings = List.of(
				acc("BS", "-표준계정코드 미사용-", "사채", "80", "", "", ""),
				acc("BS", "-표준계정코드 미사용-", "장기차입금", "12", "", "", ""));
		assertEquals(92L, new Statement(siblings).borrowings("thstrm_amount"));
	}

	@Test
	void 설비투자는_유형자산_취득에_무형자산_취득_행을_모두_더한다() {
		// 계약 v2 FCF: 영업현금흐름 − 유형·무형 영업자산의 현금 취득액. 무형자산은 여러 행으로 나뉘어 따로 나가는 회사가 있다(예: 디케이티)
		var rows = List.of(
				acc("CF", "ifrs-full_PurchaseOfPropertyPlantAndEquipmentClassifiedAsInvestingActivities", "유형자산의 취득", "-30", "", "-20", ""),
				acc("CF", "ifrs-full_PurchaseOfIntangibleAssetsClassifiedAsInvestingActivities", "무형자산의 취득", "-10", "", "", ""),
				acc("CF", "dart_PurchaseOfIntangibleAssetsUnderDevelopment", "건설중인무형자산의 취득", "-5", "", "", ""),
				acc("CF", "-표준계정코드 미사용-", "무형자산취득", "-2", "", "", ""),
				acc("CF", "-표준계정코드 미사용-", "무형자산취득관련선급금의증가", "-100", "", "", ""), // 운전자본 조정
				acc("CF", "dart_PurchaseOfInvestmentProperty", "투자부동산의 취득", "-100", "", "", ""), // 영업자산 아님
				acc("BS", "ifrs-full_IntangibleAssetsOtherThanGoodwill", "무형자산", "-100", "", "", ""));
		assertEquals(47L, new Statement(rows).capex("thstrm_amount"));
		assertEquals(20L, new Statement(rows).capex("frmtrm_amount")); // 무형자산 취득 행이 비었으면 유형자산만
		assertNull(new Statement(rows.subList(1, rows.size())).capex("thstrm_amount")); // 유형자산 취득이 없으면 값 없음
	}

	@Test
	void 분기_손익은_누계와_석_달_현금흐름_단독은_직전_분기_누계를_뺀다() {
		var q = List.of(
				acc("IS", "ifrs-full_Revenue", "매출액", "70", "200", "60", "180"),
				acc("BS", "ifrs-full_Assets", "자산총계", "500", "", "450", ""),
				acc("BS", "-표준계정코드 미사용-", "단기차입금", "8", "", "", ""),
				acc("BS", "-표준계정코드 미사용-", "사채", "2", "", "", ""),
				acc("BS", "-표준계정코드 미사용-", "장기차입부채", "5", "", "", ""),
				acc("CF", "ifrs-full_CashFlowsFromUsedInOperatingActivities", "영업활동현금흐름", "90", "", "70", ""),
				acc("CF", "ifrs-full_PurchaseOfPropertyPlantAndEquipmentClassifiedAsInvestingActivities", "유형자산의 취득", "-30", "", "", ""),
				acc("CF", "ifrs-full_PurchaseOfIntangibleAssetsClassifiedAsInvestingActivities", "무형자산의 취득", "-6", "", "", ""));
		var prev = List.of(acc("CF", "ifrs-full_CashFlowsFromUsedInOperatingActivities", "영업활동현금흐름", "50", "", "", ""),
				acc("CF", "ifrs-full_PurchaseOfPropertyPlantAndEquipmentClassifiedAsInvestingActivities", "유형자산의 취득", "-20", "", "", ""),
				acc("CF", "ifrs-full_PurchaseOfIntangibleAssetsClassifiedAsInvestingActivities", "무형자산의 취득", "-1", "", "", ""));
		var annual = List.of(acc("IS", "ifrs-full_Revenue", "매출액", "250", "", "230", ""));

		var rows = CoreFinancials.rows(new Period(2026, 9), new Statement(q), new Statement(annual), new Statement(prev));
		assertEquals(List.of("2026Q3", "2026Q3", "2025Q3", "FY2025", "FY2024"), rows.stream().map(r -> r.get("period")).toList());
		var cum = rows.get(0);
		assertEquals(200L, cum.get("revenue"));
		assertEquals(500L, cum.get("totalAssets"));
		assertEquals(15L, cum.get("borrowings"));
		assertEquals(36L, cum.get("capex"));
		var single = rows.get(1);
		assertEquals("QUARTER", single.get("periodType"));
		assertEquals(70L, single.get("revenue"));
		assertEquals(40L, single.get("cfo"));
		assertEquals(15L, single.get("capex")); // 누계 36 − 직전 분기 누계 21
		assertNull(single.get("totalAssets"));
		assertEquals(180L, rows.get(2).get("revenue"));
		assertNull(rows.get(2).get("totalAssets")); // 전년 BS 열은 전년 말이라 동기 값이 아니다
		assertEquals(230L, rows.get(4).get("revenue"));

		// 1분기: 누계가 곧 단독이라 단독 행이 없고, 전년 동기는 frmtrm_add_amount (frmtrm_amount는 비어 있다)
		var q1 = CoreFinancials.rows(new Period(2026, 3), new Statement(List.of(acc("IS", "ifrs-full_Revenue", "매출액", "70", "70", "", "60"))),
				new Statement(annual), Statement.EMPTY);
		assertEquals(List.of("2026Q1", "2025Q1", "FY2025", "FY2024"), q1.stream().map(r -> r.get("period")).toList());
		assertEquals(60L, q1.get(1).get("revenue"));
	}

	@Test
	void 재무_행마다_연결_별도를_적고_값이_없는_행은_비운다() {
		var q = new Statement(List.of(acc("IS", "ifrs-full_Revenue", "매출액", "70", "200", "", "180")));
		var annual = new Statement(List.of(acc("IS", "ifrs-full_Revenue", "매출액", "250", "", "", "")), true);
		var rows = CoreFinancials.rows(new Period(2026, 9), q, annual, Statement.EMPTY);
		assertEquals(java.util.Arrays.asList("CONSOLIDATED", "CONSOLIDATED", "CONSOLIDATED", "SEPARATE", null),
				rows.stream().map(r -> r.get("consolidation")).toList());
	}

	@Test
	void 감사의견과_계속기업() {
		var annual = List.of(Map.of("bsns_year", "제57기\n(당기)", "adt_opinion", "적정의견", "adtor", "삼정회계법인",
				"emphs_matter", "해당사항 없음", "core_adt_matter", "1. 재고 평가\n2. 매출 인식", "adt_reprt_spcmnt_matter", "-"));
		var latest = List.of(Map.of("bsns_year", "제58기 3분기", "emphs_matter", "계속기업 존속능력에 유의적 의문", "adt_reprt_spcmnt_matter", "-"));
		var a = AuditOpinion.of(annual, latest);
		assertEquals("적정", a.get("opinion"));
		assertNull(a.get("emphasis"));
		assertEquals(List.of("재고 평가", "매출 인식"), a.get("keyAuditMatters"));
		assertTrue((Boolean) a.get("goingConcern"));
	}

	@Test
	void 최대주주는_보통주_본인과_특수관계인_합계() {
		var h = Governance.largestHolder(List.of(
				Map.of("nm", "삼성생명보험㈜", "relate", "최대주주 본인", "stock_knd", "보통주", "trmend_posesn_stock_qota_rt", "8.51"),
				Map.of("nm", "계", "relate", "-", "stock_knd", "보통주", "trmend_posesn_stock_qota_rt", "20.12")));
		assertEquals("삼성생명보험㈜", h.get("name"));
		assertEquals(new BigDecimal("0.0851"), h.get("ratio"));
		assertEquals(new BigDecimal("0.2012"), h.get("ratioWithRelated"));
	}

	@Test
	void 최대주주_주식종류는_의결권_있는_주식도_보통주로_본다() {
		// SK하이닉스 2026 반기: stock_knd가 "의결권 있는 주식", relate가 "최대주주"
		var h = Governance.largestHolder(List.of(
				Map.of("nm", "SK스퀘어(주)", "relate", "최대주주", "stock_knd", "의결권 있는 주식", "trmend_posesn_stock_qota_rt", "20.50"),
				Map.of("nm", "계", "relate", "-", "stock_knd", "의결권 있는 주식", "trmend_posesn_stock_qota_rt", "20.50"),
				Map.of("nm", "계", "relate", "-", "stock_knd", "기타", "trmend_posesn_stock_qota_rt", "-")));
		assertEquals("SK스퀘어(주)", h.get("name"));
		assertEquals(new BigDecimal("0.205"), h.get("ratioWithRelated"));
		// 의결권 없는 보통주는 제외
		assertNull(Governance.largestHolder(List.of(
				Map.of("nm", "A", "relate", "최대주주", "stock_knd", "의결권 없는 보통주", "trmend_posesn_stock_qota_rt", "1.00"))));
	}

	@Test
	void 값이_모두_대시인_표는_빈_표() {
		// SK하이닉스 2026 3분기 hyslrSttus: status 000인데 값이 모두 "-"
		assertTrue(Governance.blank(List.of(
				Map.of("nm", "-", "stock_knd", "-", "trmend_posesn_stock_qota_rt", "-"),
				Map.of("nm", "계", "stock_knd", "-", "trmend_posesn_stock_qota_rt", "-")), "trmend_posesn_stock_qota_rt"));
		assertTrue(Governance.blank(List.of(), "trmend_posesn_stock_qota_rt"));
		// 값이 하나라도 있으면 빈 표가 아니다 (파싱 실패를 직전 보고서로 덮지 않기 위해)
		assertFalse(Governance.blank(List.of(
				Map.of("nm", "-", "trmend_posesn_stock_qota_rt", "-"),
				Map.of("nm", "SK스퀘어(주)", "trmend_posesn_stock_qota_rt", "20.50")), "trmend_posesn_stock_qota_rt"));
	}

	@Test
	void 기준일_뒤_정정본_응답은_빼고_issues에_남긴다() {
		List<Map<String, Object>> issues = new java.util.ArrayList<>();
		var ok = List.of(Map.of("rcept_no", "20261116001482"));
		assertEquals(ok, Corrections.beforeDeadline(ok, "20261208", "x", issues));
		var late = List.of(Map.of("rcept_no", "20261116001482"), Map.of("rcept_no", "20261210000001"));
		assertEquals(List.of(), Corrections.beforeDeadline(late, "20261208", "fnlttSinglAcntAll 2026.09", issues));
		assertEquals(1, issues.size());
		assertEquals("20261210000001", issues.get(0).get("rceptNo"));
	}

	@Test
	void 그_기간에_연결_재무가_없으면_별도_재무를_쓰고_issues에_남긴다() {
		// 알지노믹스·에코프로머티 2025 사업보고서: OpenDART에 CFS가 없고(013) OFS만 있다
		List<Map<String, Object>> issues = new java.util.ArrayList<>();
		var ofs = List.of(Map.of("rcept_no", "20260323001381"));
		Map<String, List<Map<String, String>>> dart = Map.of("CFS", List.of(), "OFS", ofs);
		assertEquals(new Statement(ofs, true), Statement.orSeparate(dart::get, "CFS", "fnlttSinglAcntAll 2025.12", issues));
		assertEquals("SEPARATE_FALLBACK", issues.get(0).get("code"));
		// 연결이 있으면 그대로, 원래 별도 기준이면 다시 부르지 않는다
		var cfs = List.of(Map.of("rcept_no", "20261116001482"));
		assertEquals(new Statement(cfs, false), Statement.orSeparate(Map.of("CFS", cfs, "OFS", ofs)::get, "CFS", "x", issues));
		assertEquals(new Statement(List.of(), true), Statement.orSeparate(Map.of("OFS", List.<Map<String, String>>of())::get, "OFS", "x", issues));
		assertEquals(1, issues.size());
	}

	@Test
	void 투자처_이름은_한글_음역_영문약자와_주식종류_주석표시를_맞춰_비교한다() {
		// 지주사 타법인출자현황(inv_prm)과 DART 회사명이 서로 다르게 적힌 실제 사례
		String[][] same = {
				{"엘지전자(주)", "LG전자"}, {" 에스케이하이닉스㈜", "SK하이닉스"}, {"씨제이씨지브이(주)", "CJ CGV"},
				{"(주)씨제이이엔엠", "CJ ENM"}, {"(주)원익아이피에스", "원익IPS"}, {"SK바이오팜㈜", "에스케이바이오팜"},
				{"LS일렉트릭(*1)", "엘에스일렉트릭"}, {"(주)엘지유플러스", "LG유플러스"}, {"엘지이노텍", "LG이노텍"}, {"케이티앤지", "KT&G"},
				{"㈜대한항공 보통주 (주2)", "대한항공"}, {"롯데칠성음료 보통주 ", "롯데칠성음료"},
				{"(주)아모레퍼시픽(보통주)", "아모레퍼시픽"}, {"(주)현대백화점(*1,4)", "현대백화점"},
				{"오씨아이 주식회사 \n(*2)(*3)(*6)", "OCI"},
				{"비나텍엘지", "비나텍LG"}}; // 앞에 글자 이름 하나(비)가 있어도 뒤 약자는 바꾼다
		for (String[] p : same) {
			var shared = new java.util.HashSet<>(CompanyNames.keys(p[0]));
			shared.retainAll(CompanyNames.keys(p[1]));
			assertFalse(shared.isEmpty(), p[0] + " " + CompanyNames.keys(p[0]) + " / " + CompanyNames.keys(p[1]));
		}
		// 글자 이름 하나만 있는 한글 회사명은 바꾸지 않는다
		assertEquals(java.util.Set.of("이마트"), CompanyNames.keys("(주)이마트"));
		assertEquals(java.util.Set.of("에스원"), CompanyNames.keys("에스원"));
		assertEquals(java.util.Set.of("오리온"), CompanyNames.keys("오리온"));
		// 다른 회사끼리는 키가 겹치지 않는다
		assertTrue(java.util.Collections.disjoint(CompanyNames.keys("LG전자"), CompanyNames.keys("LG화학")));
	}

	@Test
	void 이름이_같은_회사가_여럿이면_원래_이름이_같은_쪽과_최근_거래된_쪽을_고른다() {
		var oldPne = new ListedCompanies.Corp("원익피앤이", new ListedCompanies.Listed("131390", 1L), "20221128"); // 2022년 상장폐지
		var pne = new ListedCompanies.Corp("원익피앤이", new ListedCompanies.Listed("217820", 2L), "20261208");
		var digi = new ListedCompanies.Corp("디지아이", new ListedCompanies.Listed("043360", 3L), "20261208");
		var dgi = new ListedCompanies.Corp("DGI", new ListedCompanies.Listed("099520", 4L), "20261208");
		var noTrade = new ListedCompanies.Corp("SK", new ListedCompanies.Listed("003600", null), null);
		var sk = new ListedCompanies.Corp("SK", new ListedCompanies.Listed("034730", 5L), "20261208");
		for (var corps : List.of(List.of(oldPne, pne, digi, dgi, noTrade, sk), List.of(sk, noTrade, dgi, digi, pne, oldPne))) {
			var listed = ListedCompanies.of(corps);
			assertEquals("217820", listed.find("(주)원익피앤이").stockCode());
			assertEquals("043360", listed.find("(주)디지아이").stockCode());
			assertEquals("099520", listed.find("DGI").stockCode());
			assertEquals("034730", listed.find("SK㈜").stockCode());
		}
		// 첫 키는 바꾸지 않은 이름: 원래 이름이 같은 회사를 먼저 찾는다
		assertEquals("디지아이", CompanyNames.keys("(주)디지아이").iterator().next());
		assertEquals("lg전자", CompanyNames.keys("LG전자").iterator().next());
	}
}
