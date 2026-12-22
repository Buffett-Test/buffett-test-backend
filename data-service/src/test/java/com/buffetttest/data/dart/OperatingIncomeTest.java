package com.buffetttest.data.dart;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class OperatingIncomeTest {

	@Test
	void 영업수익에_영업이익_코드가_잘못_붙어_있으면_이름으로_찾는다() {
		// 롯데렌탈 2022년 사업보고서
		Statement statement = new Statement(List.of(
				Map.of("sj_div", "IS", "account_id", "dart_OperatingIncomeLoss", "account_nm", "영업수익", "thstrm_amount", "2738"),
				Map.of("sj_div", "IS", "account_id", "-표준계정코드 미사용-", "account_nm", "영업이익", "thstrm_amount", "308")));

		assertEquals(308L, statement.pick(Account.OP, "thstrm_amount"));
		assertEquals(2738L, statement.pick(Account.REVENUE, "thstrm_amount"));
	}
}
