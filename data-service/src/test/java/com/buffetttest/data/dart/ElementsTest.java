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
		assertEquals(17_693_000L, Elements.shares(17_693_000L, own, 74_693_696L)); // 주 단위 (삼성전기)
		assertEquals(17_693_000L, Elements.shares(17_693L, own, 74_693_696L)); // 천 주 단위
		assertNull(Elements.shares(5L, own, 74_693_696L)); // 어느 쪽도 맞지 않음
	}

	@Test
	void 배당은_보통주_원_단위와_소수_비율() {
		List<Map<String, String>> rows = List.of(
				Map.of("se", "주당 현금배당금(원)", "stock_knd", "보통주", "thstrm", "1,083", "frmtrm", "1,444", "lwfr", "1,444"),
				Map.of("se", "주당 현금배당금(원)", "stock_knd", "우선주", "thstrm", "1,084", "frmtrm", "1,445", "lwfr", "1,445"),
				Map.of("se", "현금배당금총액(백만원)", "stock_knd", "-", "thstrm", "7,358,000", "frmtrm", "9,809,438", "lwfr", "-"),
				Map.of("se", "(연결)현금배당성향(%)", "stock_knd", "-", "thstrm", "26.5", "frmtrm", "29.2", "lwfr", "-"));
		var d = Elements.dividends(new Period(2026, 9), rows);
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
	void 분기_손익은_누계와_석_달_현금흐름_단독은_직전_분기_누계를_뺀다() {
		var q = List.of(
				acc("IS", "ifrs-full_Revenue", "매출액", "70", "200", "60", "180"),
				acc("BS", "ifrs-full_Assets", "자산총계", "500", "", "450", ""),
				acc("BS", "-표준계정코드 미사용-", "단기차입금", "8", "", "", ""),
				acc("BS", "-표준계정코드 미사용-", "사채", "2", "", "", ""),
				acc("BS", "-표준계정코드 미사용-", "장기차입부채", "5", "", "", ""),
				acc("CF", "ifrs-full_CashFlowsFromUsedInOperatingActivities", "영업활동현금흐름", "90", "", "70", ""),
				acc("CF", "ifrs-full_PurchaseOfPropertyPlantAndEquipmentClassifiedAsInvestingActivities", "유형자산의 취득", "-30", "", "", ""));
		var prev = List.of(acc("CF", "ifrs-full_CashFlowsFromUsedInOperatingActivities", "영업활동현금흐름", "50", "", "", ""));
		var annual = List.of(acc("IS", "ifrs-full_Revenue", "매출액", "250", "", "230", ""));

		var rows = Elements.coreRows(new Period(2026, 9), q, annual, prev);
		assertEquals(List.of("2026Q3", "2026Q3", "2025Q3", "FY2025", "FY2024"), rows.stream().map(r -> r.get("period")).toList());
		var cum = rows.get(0);
		assertEquals(200L, cum.get("revenue"));
		assertEquals(500L, cum.get("totalAssets"));
		assertEquals(15L, cum.get("borrowings"));
		assertEquals(30L, cum.get("capex"));
		var single = rows.get(1);
		assertEquals("QUARTER", single.get("periodType"));
		assertEquals(70L, single.get("revenue"));
		assertEquals(40L, single.get("cfo"));
		assertNull(single.get("totalAssets"));
		assertEquals(180L, rows.get(2).get("revenue"));
		assertNull(rows.get(2).get("totalAssets")); // 전년 BS 열은 전년 말이라 동기 값이 아니다
		assertEquals(230L, rows.get(4).get("revenue"));

		// 1분기: 누계가 곧 단독이라 단독 행이 없고, 전년 동기는 frmtrm_add_amount (frmtrm_amount는 비어 있다)
		var q1 = Elements.coreRows(new Period(2026, 3), List.of(acc("IS", "ifrs-full_Revenue", "매출액", "70", "70", "", "60")), annual, List.of());
		assertEquals(List.of("2026Q1", "2025Q1", "FY2025", "FY2024"), q1.stream().map(r -> r.get("period")).toList());
		assertEquals(60L, q1.get(1).get("revenue"));
	}

	@Test
	void 감사의견과_계속기업() {
		var annual = List.of(Map.of("bsns_year", "제57기\n(당기)", "adt_opinion", "적정의견", "adtor", "삼정회계법인",
				"emphs_matter", "해당사항 없음", "core_adt_matter", "1. 재고 평가\n2. 매출 인식", "adt_reprt_spcmnt_matter", "-"));
		var latest = List.of(Map.of("bsns_year", "제58기 3분기", "emphs_matter", "계속기업 존속능력에 유의적 의문", "adt_reprt_spcmnt_matter", "-"));
		var a = Elements.audit(annual, latest);
		assertEquals("적정", a.get("opinion"));
		assertNull(a.get("emphasis"));
		assertEquals(List.of("재고 평가", "매출 인식"), a.get("keyAuditMatters"));
		assertTrue((Boolean) a.get("goingConcern"));
	}

	@Test
	void 최대주주는_보통주_본인과_특수관계인_합계() {
		var h = Elements.largestHolder(List.of(
				Map.of("nm", "삼성생명보험㈜", "relate", "최대주주 본인", "stock_knd", "보통주", "trmend_posesn_stock_qota_rt", "8.51"),
				Map.of("nm", "계", "relate", "-", "stock_knd", "보통주", "trmend_posesn_stock_qota_rt", "20.12")));
		assertEquals("삼성생명보험㈜", h.get("name"));
		assertEquals(new BigDecimal("0.0851"), h.get("ratio"));
		assertEquals(new BigDecimal("0.2012"), h.get("ratioWithRelated"));
	}

	@Test
	void 최대주주_주식종류는_의결권_있는_주식도_보통주로_본다() {
		// SK하이닉스 2026 반기: stock_knd가 "의결권 있는 주식", relate가 "최대주주"
		var h = Elements.largestHolder(List.of(
				Map.of("nm", "SK스퀘어(주)", "relate", "최대주주", "stock_knd", "의결권 있는 주식", "trmend_posesn_stock_qota_rt", "20.50"),
				Map.of("nm", "계", "relate", "-", "stock_knd", "의결권 있는 주식", "trmend_posesn_stock_qota_rt", "20.50"),
				Map.of("nm", "계", "relate", "-", "stock_knd", "기타", "trmend_posesn_stock_qota_rt", "-")));
		assertEquals("SK스퀘어(주)", h.get("name"));
		assertEquals(new BigDecimal("0.205"), h.get("ratioWithRelated"));
		// 의결권 없는 보통주는 제외
		assertNull(Elements.largestHolder(List.of(
				Map.of("nm", "A", "relate", "최대주주", "stock_knd", "의결권 없는 보통주", "trmend_posesn_stock_qota_rt", "1.00"))));
	}

	@Test
	void 값이_모두_대시인_표는_빈_표() {
		// SK하이닉스 2026 3분기 hyslrSttus: status 000인데 값이 모두 "-"
		assertTrue(Elements.blank(List.of(
				Map.of("nm", "-", "stock_knd", "-", "trmend_posesn_stock_qota_rt", "-"),
				Map.of("nm", "계", "stock_knd", "-", "trmend_posesn_stock_qota_rt", "-")), "trmend_posesn_stock_qota_rt"));
		assertTrue(Elements.blank(List.of(), "trmend_posesn_stock_qota_rt"));
		// 값이 하나라도 있으면 빈 표가 아니다 (파싱 실패를 직전 보고서로 덮지 않기 위해)
		assertFalse(Elements.blank(List.of(
				Map.of("nm", "-", "trmend_posesn_stock_qota_rt", "-"),
				Map.of("nm", "SK스퀘어(주)", "trmend_posesn_stock_qota_rt", "20.50")), "trmend_posesn_stock_qota_rt"));
	}

	@Test
	void 기준일_뒤_정정본_응답은_빼고_issues에_남긴다() {
		List<Map<String, Object>> issues = new java.util.ArrayList<>();
		var ok = List.of(Map.of("rcept_no", "20261116001482"));
		assertEquals(ok, Elements.beforeDeadline(ok, "20261208", "x", issues));
		var late = List.of(Map.of("rcept_no", "20261116001482"), Map.of("rcept_no", "20261210000001"));
		assertEquals(List.of(), Elements.beforeDeadline(late, "20261208", "fnlttSinglAcntAll 2026.09", issues));
		assertEquals(1, issues.size());
		assertEquals("20261210000001", issues.get(0).get("rceptNo"));
	}
}
