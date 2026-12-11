package com.buffetttest.data.dart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class IndustryTest {

	@Test
	void 지주회사는_HOLDING_금융지주는_FINANCIAL() {
		assertEquals("HOLDING", Industry.companyType("64992", "SK(주)"));
		assertEquals("FINANCIAL", Industry.companyType("64992", "(주)KB금융지주"));
		assertEquals("FINANCIAL", Industry.companyType("64992", "메리츠금융지주(주)"));
	}

	@Test
	void 금융은_중분류_64_65_66() {
		assertEquals("FINANCIAL", Industry.companyType("64191", "x")); // 은행
		assertEquals("FINANCIAL", Industry.companyType("651", "x"));   // 보험
		assertEquals("FINANCIAL", Industry.companyType("66", "x"));
	}

	@Test
	void 사이클_업종_코드는_앞자리로_판정() {
		for (String code : new String[] {"2611", "26120", "201", "20111", "20411", "24111", "311", "3111", "31113", "501", "192", "411", "42"}) {
			assertEquals("CYCLICAL", Industry.companyType(code, "x"), code);
		}
	}

	@Test
	void 나머지는_일반() {
		assertEquals("GENERAL", Industry.companyType("264", "x"));   // 삼성전자: 대표 업종이 통신장비
		assertEquals("GENERAL", Industry.companyType("30121", "x")); // 현대자동차
		assertEquals("GENERAL", Industry.companyType("2613", "x"));  // 반도체 아닌 전자부품
		assertEquals("GENERAL", Industry.companyType("21", "x"));    // 의약품은 화학(20) 아님
		assertEquals("GENERAL", Industry.companyType("3011", "x"));  // 자동차용 엔진. 조선(311) 아님
		assertEquals("GENERAL", Industry.companyType("20423", "x")); // 화장품: 화학(20) 안의 2042는 사이클 아님
		assertEquals("GENERAL", Industry.companyType("20422", "x")); // 세제·생활용품
		assertEquals("GENERAL", Industry.companyType("2042", "x"));
	}

	@Test
	void 중분류는_앞_두자리_코드가_없으면_null() {
		assertEquals("26", Industry.division("264"));
		assertNull(Industry.division(""));
		assertNull(Industry.companyType(null, "x"));
	}
}
