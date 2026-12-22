package com.buffetttest.data.dart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.buffetttest.data.dart.ListedCompanies.Corp;
import com.buffetttest.data.dart.ListedCompanies.Listed;
import com.buffetttest.data.dart.Reports.Period;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ElementSectionsTest {

	/** 연결(CFS)은 없고 별도(OFS)만 있는 회사의 응답 */
	private static DartClient separateOnly(String rceptNo) {
		DartClient dart = mock(DartClient.class);
		when(dart.get(eq("fnlttSinglAcntAll"), any(), eq(true))).thenAnswer(call -> {
			Map<String, String> params = call.getArgument(1);
			JsonNode json = JsonMapper.builder().build().readTree(params.get("fs_div").equals("CFS") ? "{\"status\": \"013\"}"
					: "{\"status\": \"000\", \"list\": [{\"rcept_no\": \"" + rceptNo + "\"}]}");
			return json;
		});
		return dart;
	}

	@Test
	void 재무제표는_별도로_대체하고_마감_뒤_정정본이면_비운다() {
		List<Map<String, Object>> issues = new ArrayList<>();
		Statement kept = Statement.load(separateOnly("20261116000001"), "1", "CFS", new Period(2026, 9), "20261218", issues);
		assertEquals("20261116000001", kept.rceptNo());
		assertEquals(List.of("SEPARATE_FALLBACK"), issues.stream().map(i -> i.get("code")).toList());
		Statement late = Statement.load(separateOnly("20261221000001"), "1", "CFS", new Period(2026, 9), "20261218", issues);
		assertTrue(late.isEmpty());
		assertNull(late.rceptNo());
		assertEquals(List.of("SEPARATE_FALLBACK", "SEPARATE_FALLBACK", "POST_DEADLINE_CORRECTION"), issues.stream().map(i -> i.get("code")).toList());
	}

	@Test
	void 이자_지급은_영업과_재무_분류를_절댓값으로_더한다() {
		Statement st = new Statement(List.of(
				Map.of("sj_div", "CF", "account_id", "ifrs-full_InterestPaidClassifiedAsOperatingActivities", "account_nm", "이자비용 납부", "x", "-30"),
				Map.of("sj_div", "CF", "account_id", "-", "account_nm", "이자의 지급", "x", "-5"),
				Map.of("sj_div", "IS", "account_id", "-", "account_nm", "이자의 지급", "x", "-100")));
		assertEquals(35L, st.interestPaid("x"));
		assertNull(st.interestPaid("y"));
	}

	@Test
	void 회사채_미상환_잔액은_합계_행이고_대시면_0() {
		assertEquals(500L, ShareholderReturns.bondsOutstanding(List.of(Map.of("remndr_exprtn2", "공모", "sm", "300"), Map.of("remndr_exprtn2", "합계", "sm", "500"))));
		assertEquals(0L, ShareholderReturns.bondsOutstanding(List.of(Map.of("remndr_exprtn2", "합계", "sm", "-"))));
		assertNull(ShareholderReturns.bondsOutstanding(List.of()));
	}

	@Test
	void 증자와_최대주주_변동은_기준일부터_그_뒤만() {
		assertEquals(List.of("2026-03-02", "2023-12-18"), ShareholderReturns.capitalChanges(List.of(Map.of("isu_dcrs_de", "2023.12.18"),
				Map.of("isu_dcrs_de", "2023.12.17"), Map.of("isu_dcrs_de", "2026.03.02"), Map.of("isu_dcrs_de", "-")), "20231218")
				.stream().map(c -> c.get("date")).toList());
		assertEquals(List.of("2023-12-18"), Governance.changes(List.of(Map.of("change_on", "2023년 12월 18일"), Map.of("change_on", "2023.12.17")),
				"20231218").stream().map(c -> c.get("date")).toList());
	}

	@Test
	void 상장_보유지분은_장부가_큰_10곳과_경영참여는_모두() {
		ListedCompanies listed = ListedCompanies.of(IntStream.rangeClosed(1, 13)
				.mapToObj(i -> new Corp("회사" + i, new Listed("" + i, i == 13 ? null : 100L), "20261218")).toList());
		// 장부가는 회사1이 가장 크다. 회사12만 경영참여, 회사13은 상장주식수가 없어 비상장으로 본다
		List<Map<String, String>> rows = IntStream.rangeClosed(1, 13).mapToObj(i -> Map.of("inv_prm", "회사" + i,
				"trmend_blce_acntbk_amount", "" + (100 - i), "invstmnt_purps", i == 12 ? "경영참여" : "단순투자")).toList();
		assertEquals(List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "12"),
				ListedHoldings.items(rows.reversed(), listed).stream().map(h -> h.get("stockCode")).toList());
	}
}
