package com.buffetttest.data.dart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** 재무상태표에서 차입금을 읽는 규칙. 이름은 구성종목의 2025 사업보고서에 실제로 나온 것이다 */
class BorrowingsTest {

	/** "이름=금액" 행을 자산 행 사이에 하나씩 떨어뜨려 놓는다 */
	private static Long read(String... rows) {
		List<Map<String, String>> list = new ArrayList<>();
		list.add(row("자산총계", "1000"));
		list.add(Map.of("sj_div", "BS", "account_id", "ifrs-full_Liabilities", "account_nm", "부채총계", "thstrm_amount", "500"));
		for (String r : rows) {
			list.add(row(r.split("=")[0], r.split("=")[1]));
			list.add(row("기타유동부채", "7"));
		}
		return new Statement(list).borrowings("thstrm_amount");
	}

	private static Map<String, String> row(String name, String amount) {
		return Map.of("sj_div", "BS", "account_nm", name, "thstrm_amount", amount);
	}

	@Test
	void 사채를_묶은_이름과_유동_비유동_표기도_차입금으로_읽는다() {
		assertEquals(30L, read("차입금 및 사채=10", "차입금 및 사채=20")); // 한화
		assertEquals(30L, read("단기차입금및사채=10", "장기차입금및사채=20")); // 롯데지주
		assertEquals(60L, read("유동성장기차입금및사채=10", "단기차입금및사채=20", "장기차입금및사채=30")); // 대우건설
		assertEquals(30L, read("유동성차입금및사채=10", "비유동성차입금및사채=20")); // GS
		assertEquals(30L, read("유동차입금및사채=10", "비유동차입금및사채=20")); // 한화시스템
		assertEquals(30L, read("차입금(유동)=10", "차입금(비유동)=20")); // SFA
		assertEquals(30L, read("차입금 등=10", "차입금 등=20")); // 팬오션
		assertEquals(30L, read("단기차입금및유동성장기부채=10", "차입금및사채=20")); // DL이앤씨
		assertEquals(20L, read("장기차입금(사채포함)=20")); // 기가비스
		assertEquals(5L, read("유동성전환사채=5")); // 큐리옥스
		assertEquals(60L, read("비유동차입금(사채포함)의 유동성 대체 부분=10", "유동 차입금(사채 포함)=20", "비유동차입금(사채 포함)의 비유동성 부분=30")); // 하나머티리얼즈
		assertEquals(30L, read("유동 차입금 및 비유동차입금(사채 포함)의 유동성 대체 부분 합계=10", "비유동차입금(사채 포함)의 비유동성 부분=20")); // 현대모비스
		assertEquals(100L, read("유동사채=10", "단기차입금=20", "비유동사채=30", "비유동차입금=40")); // 한국콜마
		assertEquals(60L, read("단기차입금=10", "유동사채및장기차입금=20", "사채 및 장기차입금=30")); // LG유플러스, 삼성물산
		assertEquals(30L, read("단기이자부차입금=10", "장기이자부차입금=20")); // SK가스
		assertEquals(30L, read("단기차입금(사채제외)=10", "비유동금융기관차입금(사채 제외)의 비유동성 대체 부분=20")); // 에프에스티
		assertEquals(30L, read("유동성장기채무=10", "유동성장기부채=20")); // 삼성물산
	}

	@Test
	void 전환권조정과_이름만_비슷한_행은_더하지_않는다() {
		assertEquals(10L, read("전환사채=10", "전환사채전환권조정=-3"));
		assertEquals(10L, read("단기차입금=10", "미청구공사채권=9", "유동성장기미지급금=8", "유동성장기금융상품=7"));
	}

	@Test
	void 이름이_다른_하위_행도_상위_합계와_두_번_더하지_않는다() {
		// 현대해상: 차입부채 = 사채 + 기타차입금
		assertEquals(30L, new Statement(List.of(row("차입부채", "30"), row("사채", "20"), row("기타차입금", "10"))).borrowings("thstrm_amount"));
	}

	@Test
	void 차입_관련_행이_하나도_없으면_무차입으로_0이다() {
		assertEquals(0L, read("매입채무=10", "리스부채=5", "기타유동비금융부채=3", "파생상품부채=2")); // 리노공업, HPSP
	}

	@Test
	void 차입금이_섞였을_수_있는_금융부채만_있으면_값_없음이다() {
		assertNull(read("단기금융부채=10", "장기금융부채=20")); // GS건설
		assertNull(read("유동금융부채=10")); // 한국전력
		assertNull(read("기타유동금융부채=10")); // JYP Ent.
		assertNull(read("전환사채전환권조정=-5")); // 피노: 조정 행만 있고 원금 행이 없다
		assertNull(read("예수부채=10")); // 은행
		assertNull(read("단기금융상품부채=10", "장기금융상품부채=20")); // 대우건설 2022년
	}

	@Test
	void 재무상태표가_없거나_그_열에_값이_없으면_무차입으로_보지_않는다() {
		assertNull(new Statement(List.of()).borrowings("thstrm_amount"));
		assertNull(new Statement(List.of(row("자산총계", "1000"), row("매입채무", "10"))).borrowings("frmtrm_amount"));
		assertNull(new Statement(List.of(row("자산총계", "1000"), row("자본금", "10"))).borrowings("thstrm_amount")); // 부채총계가 없는 자료
		assertNull(new Statement(List.of(Map.of("sj_div", "IS", "account_nm", "매출액", "thstrm_amount", "10"))).borrowings("thstrm_amount"));
	}
}
