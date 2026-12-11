package com.buffetttest.data.constituent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

class SelectionTest {

	private static final List<Selection.Stock> STOCKS = List.of(
			new Selection.Stock("A", "A", 500), new Selection.Stock("B", "B", 400),
			new Selection.Stock("C", "C", 300), new Selection.Stock("D", "D", 200),
			new Selection.Stock("E", "E", 100));

	@Test
	void 처음에는_시가총액_상위() {
		assertEquals(Set.of("A", "B", "C"), Selection.select(STOCKS, Set.of(), 3, 1));
	}

	@Test
	void 기존_종목은_완충_폭_안이면_남는다() {
		// D는 4위지만 3 + 1 안이라 남고, C는 밀려난다
		assertEquals(Set.of("A", "B", "D"), Selection.select(STOCKS, Set.of("A", "B", "D"), 3, 1));
		// E는 5위라 완충 폭 밖 → C로 바뀐다
		assertEquals(Set.of("A", "B", "C"), Selection.select(STOCKS, Set.of("A", "B", "E"), 3, 1));
	}

	@Test
	void 보통주만_대상() {
		assertTrue(Selection.eligible(row("005930", "삼성전자", "")));
		assertFalse(Selection.eligible(row("005935", "삼성전자우", "")));
		assertFalse(Selection.eligible(row("123450", "하나스팩10호", "SPAC(소속부없음)")));
		assertFalse(Selection.eligible(row("123460", "SK리츠", "")));
		assertFalse(Selection.eligible(row("123470", "어떤회사", "관리종목(소속부없음)")));
		// 외국기업은 소속부가 있거나(기술성장기업부) 코스피라 빈칸이어도 단축코드가 9로 시작한다
		assertFalse(Selection.eligible(row("950260", "인제니아테라퓨틱스(Reg.S)", "기술성장기업부")));
		assertFalse(Selection.eligible(row("900140", "엘브이엠씨홀딩스", "")));
	}

	private static Map<String, String> row(String code, String name, String sect) {
		return Map.of("ISU_CD", code, "ISU_NM", name, "SECT_TP_NM", sect, "MKTCAP", "1");
	}
}
