package com.buffetttest.data.dart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class IndustryTest {

	@Test
	void 지주회사_업종은_HOLDING_금융지주는_은행_보험_증권_주력은_증권_자본시장() {
		assertEquals("HOLDING", Industry.companyType("64992", "SK(주)", "034730"));
		assertEquals("BANK_INSURANCE", Industry.companyType("64992", "(주)KB금융지주", "105560"));
		assertEquals("BANK_INSURANCE", Industry.companyType("64992", "메리츠금융지주(주)", "138040"));
		assertEquals("CAPITAL_MARKETS", Industry.companyType("64992", "한국금융지주(주)", "071050"));
	}

	@Test
	void 금융은_은행_보험과_증권_자본시장으로_나눈다() {
		assertEquals("BANK_INSURANCE", Industry.companyType("64191", "x", "1")); // 은행
		assertEquals("BANK_INSURANCE", Industry.companyType("651", "x", "1"));   // 보험
		assertEquals("BANK_INSURANCE", Industry.companyType("64913", "x", "1")); // 카드
		assertEquals("CAPITAL_MARKETS", Industry.companyType("661", "x", "1"));  // 증권
		assertEquals("CAPITAL_MARKETS", Industry.companyType("66121", "x", "1"));
		assertEquals("CAPITAL_MARKETS", Industry.companyType("649", "x", "1"));  // 기타 금융(벤처캐피탈)
		assertEquals("BANK_INSURANCE", Industry.companyType("6499", "x", "1"));  // 649와 앞자리만 같은 코드는 아님
	}

	@Test
	void 사이클_업종_코드는_앞자리로_판정() {
		for (String code : new String[] {"2611", "26120", "201", "20111", "20411", "24111", "311", "3111", "31113", "501", "192", "411", "42"}) {
			assertEquals("CYCLICAL", Industry.companyType(code, "x", "1"), code);
		}
	}

	@Test
	void 나머지는_일반() {
		assertEquals("GENERAL", Industry.companyType("264", "x", "1"));   // 삼성전자: 대표 업종이 통신장비
		assertEquals("GENERAL", Industry.companyType("30121", "x", "1")); // 현대자동차
		assertEquals("GENERAL", Industry.companyType("2613", "x", "1"));  // 반도체 아닌 전자부품
		assertEquals("GENERAL", Industry.companyType("21", "x", "1"));    // 의약품은 화학(20) 아님
		assertEquals("GENERAL", Industry.companyType("3011", "x", "1"));  // 자동차용 엔진. 조선(311) 아님
		assertEquals("GENERAL", Industry.companyType("20423", "x", "1")); // 화장품: 화학(20) 안의 2042는 사이클 아님
		assertEquals("GENERAL", Industry.companyType("20422", "x", "1")); // 세제·생활용품
		assertEquals("GENERAL", Industry.companyType("2042", "x", "1"));
	}

	@Test
	void 중분류는_앞_두자리_코드가_없으면_null() {
		assertEquals("26", Industry.division("264"));
		assertNull(Industry.division(""));
		assertNull(Industry.companyType(null, "x", "1"));
		assertNull(Industry.refine(null, null, "x", 2.0, -1L));
	}

	@Test
	void 지주_성격은_이름의_홀딩스_지주_또는_업종코드_649_715() {
		assertTrue(Industry.holdingLike("2411", "POSCO홀딩스(주)"));
		assertTrue(Industry.holdingLike("241", "세아베스틸지주(주)"));
		assertTrue(Industry.holdingLike("649", "(주)효성"));
		assertTrue(Industry.holdingLike("715", "x"));
		assertFalse(Industry.holdingLike("20", "LG화학"));
		assertFalse(Industry.holdingLike("6499", "x"));
	}

	@Test
	void 지주_성격_회사는_상장_지분_시가가_시총의_50퍼센트_이상이면_HOLDING() {
		assertEquals("HOLDING", Industry.refine("CAPITAL_MARKETS", "649", "(주)효성", 1.33, 100L));
		assertEquals("HOLDING", Industry.refine("CYCLICAL", "2411", "POSCO홀딩스(주)", 0.87, 100L));
		assertEquals("HOLDING", Industry.refine("GENERAL", "20423", "아모레퍼시픽홀딩스", 0.5, 100L));
		assertEquals("CAPITAL_MARKETS", Industry.refine("CAPITAL_MARKETS", "649", "x", 0.49, 100L));
		assertEquals("CYCLICAL", Industry.refine("CYCLICAL", "241", "세아베스틸지주(주)", null, 100L)); // 자회사 비상장
	}

	@Test
	void 사업회사와_금융지주는_지분이_커도_HOLDING이_아니다() {
		assertEquals("CYCLICAL", Industry.refine("CYCLICAL", "20", "LG화학", 3.55, 100L));
		assertEquals("BANK_INSURANCE", Industry.refine("BANK_INSURANCE", "64992", "(주)KB금융지주", 2.0, 100L));
		assertEquals("CAPITAL_MARKETS", Industry.refine("CAPITAL_MARKETS", "64992", "한국금융지주(주)", 2.0, 100L));
	}

	@Test
	void 제약_연구개발_의료기기는_최근_4분기_영업손실이면_PRE_PROFIT() {
		assertEquals("PRE_PROFIT", Industry.refine("GENERAL", "21102", "x", null, -1L));
		assertEquals("PRE_PROFIT", Industry.refine("GENERAL", "70113", "x", null, -1L));
		assertEquals("PRE_PROFIT", Industry.refine("GENERAL", "27112", "x", null, -1L));
		assertEquals("GENERAL", Industry.refine("GENERAL", "21102", "x", null, 0L));
		assertEquals("GENERAL", Industry.refine("GENERAL", "21102", "x", null, null));
		assertEquals("GENERAL", Industry.refine("GENERAL", "26", "x", null, -1L));
		assertEquals("CYCLICAL", Industry.refine("CYCLICAL", "20", "x", null, -1L));
		assertEquals("HOLDING", Industry.refine("HOLDING", "70", "x", null, -1L));
	}
}
