package com.buffetttest.data.dart;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DART 기업개황의 업종코드(KSIC)로 정하는 중분류와 기업 유형. A06 라벨 전까지 쓰는 규칙(결정 기록 20절).
 * ponytail: 대표 업종 하나만 본다. 삼성전자(264)처럼 반도체 비중이 커도 대표 업종이 다르면 GENERAL. A06 라벨로 바꿀 때 해결
 */
final class Industry {

	/** 사이클 업종(결정 기록 12절): 반도체·화학·철강·조선(311 선박 건조)·해운·정유·건설 */
	private static final List<String> CYCLICAL = List.of("2611", "2612", "20", "241", "311", "501", "192", "41", "42");

	/** 화학(20) 안이지만 사이클이 아닌 세제·화장품·생활용품(2042) */
	private static final String NOT_CYCLICAL = "2042";

	private Industry() {}

	static String division(String code) {
		return code == null || code.length() < 2 ? null : code.substring(0, 2);
	}

	/** 업종코드 64992(지주회사)는 금융지주와 일반 지주가 섞여 있어 회사 이름에 "금융"이 있으면 금융으로 본다 */
	static String companyType(String code, String name) {
		String div = division(code);
		if (div == null) {
			return null;
		}
		if (code.startsWith("64992")) {
			return name.contains("금융") ? "FINANCIAL" : "HOLDING";
		}
		if (List.of("64", "65", "66").contains(div)) {
			return "FINANCIAL";
		}
		return !code.startsWith(NOT_CYCLICAL) && CYCLICAL.stream().anyMatch(code::startsWith) ? "CYCLICAL" : "GENERAL";
	}

	/** 기업개황(company.json)을 캐시로 읽어 industryCode·industryDivision·companyType */
	static Map<String, Object> of(DartClient dart, String corpCode) {
		var company = dart.get("company", Map.of("corp_code", corpCode), true);
		String code = company.path("induty_code").asString("").strip();
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("industryCode", code.isEmpty() ? null : code);
		out.put("industryDivision", division(code));
		out.put("companyType", companyType(code, company.path("corp_name").asString("")));
		return out;
	}
}
