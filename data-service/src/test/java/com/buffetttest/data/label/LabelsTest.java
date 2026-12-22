package com.buffetttest.data.label;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class LabelsTest {

	static final Map<String, String> EVIDENCE = Map.of("E02", """
			| 부문 | 매출액 |
			| DS 부문 | 600,000 |
			| DX 부문 | 300,000 |
			| SDC | 80,000 |
			| Harman | 20,000 |""");

	static Map<String, Object> seg(String label, String name, String revenue, String unit, String quote) {
		Map<String, Object> m = new HashMap<>();
		m.put("label", label);
		m.put("segmentName", name);
		m.put("revenue", revenue);
		m.put("unit", unit);
		m.put("quote", quote);
		m.put("evidenceId", "E02");
		return m;
	}

	@SuppressWarnings("unchecked")
	static List<Map<String, Object>> labels(Map<String, Object> out) {
		return (List<Map<String, Object>>) out.get("labels");
	}

	@Test
	void 확인된_매출로_비중을_계산하고_10퍼센트_이상만_큰_순서로_3개() {
		var out = Labels.select(List.of(
				seg("전자부품", "DX 부문", "300,000", "백만원", "| DX 부문 | 300,000 |"),
				seg("반도체", "DS 부문", "600,000", "백만원", "| DS 부문 | 600,000 |"),
				seg("디스플레이", "SDC", "80,000", "백만원", "| SDC | 80,000 |"),
				seg("미디어·엔터", "Harman", "20,000", "백만원", "| Harman | 20,000 |")), EVIDENCE);
		var l = labels(out);
		assertEquals(List.of("반도체", "전자부품"), l.stream().map(m -> m.get("label")).toList());
		assertEquals(0.6, (Double) l.get(0).get("share"), 1e-9);
		assertEquals(0.3, (Double) l.get(1).get("share"), 1e-9);
	}

	@Test
	void 같은_라벨의_부문_매출은_더한다() {
		var out = Labels.select(List.of(
				seg("반도체", "DS 부문", "600,000", "백만원", "| DS 부문 | 600,000 |"),
				seg("반도체", "SDC", "80,000", "백만원", "| SDC | 80,000 |"),
				seg("전자부품", "DX 부문", "300,000", "백만원", "| DX 부문 | 300,000 |")), EVIDENCE);
		assertEquals(0.68 / 0.98, (Double) labels(out).get(0).get("share"), 1e-9);
	}

	@Test
	void 원문에_없는_인용이나_인용에_없는_숫자는_매출을_버리고_라벨만_남긴다() {
		var out = Labels.select(List.of(
				seg("반도체", "DS 부문", "600,000", "백만원", "| DS 부문 | 600,000 |"),
				seg("전자부품", "DX 부문", "900,000", "백만원", "| DX 부문 | 300,000 |"),   // 숫자가 인용에 없음
				seg("디스플레이", "SDC", "80,000", "백만원", "SDC 매출 80,000")), EVIDENCE); // 인용이 원문에 없음
		var l = labels(out);
		// 매출을 확인하지 못한 부문이 있으면 비중 없이 응답 순서대로 (결정 기록 42절)
		assertEquals(List.of("반도체", "전자부품", "디스플레이"), l.stream().map(m -> m.get("label")).toList());
		assertNull(l.get(0).get("share"));
		assertEquals(2, ((List<?>) out.get("issues")).size());
		@SuppressWarnings("unchecked")
		var evidence = (List<Map<String, Object>>) out.get("evidence");
		assertEquals(List.of(true, false, false), evidence.stream().map(e -> e.get("verified")).toList());
		assertEquals("| DX 부문 | 300,000 |", evidence.get(1).get("quote"));
	}

	@Test
	void 확인된_매출이_없거나_단위가_다르면_비중_없이_응답_순서대로_3개() {
		var none = Labels.select(List.of(
				seg("반도체", "DS", null, null, "DS 부문"), seg("전자부품", "DX", null, null, "DX 부문"),
				seg("디스플레이", "SDC", null, null, "SDC"), seg("미디어·엔터", "Harman", null, null, "Harman")), EVIDENCE);
		assertEquals(List.of("반도체", "전자부품", "디스플레이"), labels(none).stream().map(m -> m.get("label")).toList());
		assertNull(labels(none).get(0).get("share"));

		var units = Labels.select(List.of(
				seg("반도체", "DS 부문", "600,000", "백만원", "| DS 부문 | 600,000 |"),
				seg("전자부품", "DX 부문", "300,000", "억원", "| DX 부문 | 300,000 |")), EVIDENCE);
		assertEquals(List.of("반도체", "전자부품"), labels(units).stream().map(m -> m.get("label")).toList());
		assertNull(labels(units).get(0).get("share"));
	}

	@Test
	void 주력_부문_매출을_확인하지_못하면_작은_부문이_100퍼센트가_되지_않게_응답_순서대로() {
		// 한화오션: 해양 부문 매출은 수출·내수로 나뉘어 합계가 없고, 기타 부문만 숫자가 있다
		var out = Labels.select(List.of(
				seg("조선", "해양", null, null, "DS 부문"),
				seg("기타", "기타", "20,000", "백만원", "| Harman | 20,000 |")), EVIDENCE);
		assertEquals(List.of("조선", "기타"), labels(out).stream().map(m -> m.get("label")).toList());
		assertNull(labels(out).get(0).get("share"));
		assertEquals("CYCLICAL", Labels.companyType("GENERAL", labels(out)));

		// 매출을 확인하지 못한 부문이 음수(△) 조정 행이면 비중은 그대로 계산한다
		var adjusted = Labels.select(List.of(
				seg("반도체", "DS 부문", "600,000", "백만원", "| DS 부문 | 600,000 |"),
				seg("전자부품", "DX 부문", "300,000", "백만원", "| DX 부문 | 300,000 |"),
				seg("기타", "조정", "△50,000", "백만원", "내부거래 제거")), EVIDENCE);
		assertEquals(600_000 / 900_000.0, (Double) labels(adjusted).get(0).get("share"), 1e-9);
	}

	/** 삼성전자 2026 3분기보고서 II-2 표(요소 ②) 그대로. 기타 행은 부문간 내부거래 제거로 음수(△) */
	static final Map<String, String> SAMSUNG = Map.of("E02", """
			(단위 : 억원, %) |
			부 문 | 주요 제품 | 매출액 | 비중 |
			DX 부문 |
			TV, 모니터, 냉장고, 세탁기, 에어컨,스마트폰, 네트워크시스템, PC 등 | 1,527,316 | 30.5% |
			DS 부문 | DRAM, NAND Flash, 모바일AP 등 | 3,563,358 | 71.2% |
			SDC | 스마트폰용 OLED패널 등 | 221,759 | 4.4% |
			Harman | 디지털 콕핏, 카오디오, 포터블 스피커 등 | 127,224 | 2.5% |
			기타 | 부문간 내부거래 제거 등 | △433,396 | △8.7% |
			총 계 | 5,006,261 | 100.0% |""");

	@Test
	void 실제_보고서_표로_비중을_계산하고_음수_조정_행은_합계에서_뺀다() {
		var out = Labels.select(List.of(
				seg("전자부품", "DX 부문", "1,527,316", "억원", "TV, 모니터, 냉장고, 세탁기, 에어컨,스마트폰, 네트워크시스템, PC 등 | 1,527,316 | 30.5% |"),
				seg("반도체", "DS 부문", "3,563,358", "억원", "DS 부문 | DRAM, NAND Flash, 모바일AP 등 | 3,563,358 | 71.2% |"),
				seg("디스플레이", "SDC", "221,759", "억원", "SDC | 스마트폰용 OLED패널 등 | 221,759 | 4.4% |"),
				seg("전자부품", "Harman", "127,224", "억원", "Harman | 디지털 콕핏, 카오디오, 포터블 스피커 등 | 127,224 | 2.5% |"),
				seg("기타", "기타", "△433,396", "억원", "기타 | 부문간 내부거래 제거 등 | △433,396 | △8.7% |")), SAMSUNG);
		var l = labels(out);
		assertEquals(List.of("반도체", "전자부품"), l.stream().map(m -> m.get("label")).toList());
		double positive = 1_527_316 + 3_563_358 + 221_759 + 127_224;
		assertEquals(3_563_358 / positive, (Double) l.get(0).get("share"), 1e-9);
		assertEquals((1_527_316 + 127_224) / positive, (Double) l.get(1).get("share"), 1e-9);
		assertEquals("CYCLICAL", Labels.companyType("GENERAL", l));
	}

	@Test
	void 표준_목록에_없는_라벨은_버리고_이슈로_남긴다() {
		var out = Labels.select(List.of(
				seg("파운드리", "DS 부문", "600,000", "백만원", "| DS 부문 | 600,000 |"),
				seg("전자부품", "DX 부문", "300,000", "백만원", "| DX 부문 | 300,000 |")), EVIDENCE);
		assertEquals(List.of("전자부품"), labels(out).stream().map(m -> m.get("label")).toList());
		assertTrue(out.get("issues").toString().contains("파운드리"));
	}

	@Test
	void 기업_유형은_일반_사이클만_라벨로_바꾸고_나머지는_1위_라벨이_사이클이면_CYCLICAL() {
		var semis = List.<Map<String, Object>>of(Map.of("label", "반도체"), Map.of("label", "전자부품"));
		assertEquals("CYCLICAL", Labels.companyType("GENERAL", semis));
		assertEquals("GENERAL", Labels.companyType("CYCLICAL", List.of(Map.of("label", "제약"))));
		assertEquals("HOLDING", Labels.companyType("HOLDING", semis));
		assertEquals("BANK_INSURANCE", Labels.companyType("BANK_INSURANCE", semis));
		assertEquals("CAPITAL_MARKETS", Labels.companyType("CAPITAL_MARKETS", semis));
		assertEquals("GENERAL", Labels.companyType("GENERAL", List.of()));
		// 1위가 기타면 라벨로 판단할 근거가 없으므로 DART 유형 그대로
		assertEquals("CYCLICAL", Labels.companyType("CYCLICAL", List.of(Map.of("label", "기타"), Map.of("label", "제약"))));
		assertEquals("GENERAL", Labels.companyType("GENERAL", List.of(Map.of("label", "기타"))));
	}

	@Test
	void 가전_휴대폰과_전력_가스도_표준_라벨() {
		var out = Labels.select(List.of(
				seg("가전·휴대폰", "DX 부문", "300,000", "백만원", "| DX 부문 | 300,000 |"),
				seg("전력·가스", "DS 부문", "600,000", "백만원", "| DS 부문 | 600,000 |")), EVIDENCE);
		assertEquals(List.of("전력·가스", "가전·휴대폰"), labels(out).stream().map(m -> m.get("label")).toList());
		assertEquals(List.of(), out.get("issues"));
	}
}
