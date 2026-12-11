package com.buffetttest.data.dart;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DART 기업개황의 업종코드(KSIC)로 정하는 중분류와 기업 유형(결정 기록 26절, 6개 유형).
 * 업종코드만으로 정하는 부분은 companyType, 재무·지분이 필요한 지주·적자 성장은 사전 선별에서 refine으로 정한다.
 * ponytail: 대표 업종 하나만 본다. 삼성전자(264)처럼 반도체 비중이 커도 대표 업종이 다르면 GENERAL. A06 라벨로 바꿀 때 해결
 */
final class Industry {

	/** 사이클 업종(결정 기록 12절): 반도체·화학·철강·조선(311 선박 건조)·해운·정유·건설 */
	private static final List<String> CYCLICAL = List.of("2611", "2612", "20", "241", "311", "501", "192", "41", "42");

	/** 화학(20) 안이지만 사이클이 아닌 세제·화장품·생활용품(2042) */
	private static final String NOT_CYCLICAL = "2042";

	/** 증권이 주력인 금융지주: 업종코드(64992)로는 은행 지주와 구분되지 않아 종목코드로 둔다. 한국금융지주(한국투자증권) */
	private static final Set<String> CAPITAL_MARKETS_HOLDINGS = Set.of("071050");

	/** 적자 성장 업종: 제약(21)·연구개발(70)·의료기기(27) */
	private static final Set<String> PRE_PROFIT_DIVISIONS = Set.of("21", "70", "27");

	private Industry() {}

	static String division(String code) {
		return code == null || code.length() < 2 ? null : code.substring(0, 2);
	}

	/**
	 * 업종코드만으로 정하는 기업 유형. 64992(지주회사)는 금융지주와 일반 지주가 섞여 있어 이름에 "금융"이 있으면 금융으로 본다.
	 * 금융은 증권·금융지원(661)·기타 금융(649, 벤처캐피탈)·증권 주력 금융지주를 증권·자본시장, 나머지(은행·보험·카드·은행 지주)를 은행·보험으로
	 */
	static String companyType(String code, String name, String stockCode) {
		String div = division(code);
		if (div == null) {
			return null;
		}
		if (code.startsWith("64992") && !name.contains("금융")) {
			return "HOLDING";
		}
		if (List.of("64", "65", "66").contains(div)) {
			return code.startsWith("661") || code.equals("649") || CAPITAL_MARKETS_HOLDINGS.contains(stockCode) ? "CAPITAL_MARKETS" : "BANK_INSURANCE";
		}
		return !code.startsWith(NOT_CYCLICAL) && CYCLICAL.stream().anyMatch(code::startsWith) ? "CYCLICAL" : "GENERAL";
	}

	/** 지주 성격으로 볼 수 있는 회사: 이름에 홀딩스·지주, 또는 업종코드 649(기타 금융)·715(회사 본부). 상장 자회사 지분이 큰 사업회사는 해당 안 됨 */
	static boolean holdingLike(String code, String name) {
		return name.contains("홀딩스") || name.contains("지주") || "649".equals(code) || "715".equals(code);
	}

	/**
	 * 재무·지분까지 본 최종 유형. 우선순위는 금융 → 지주 → 적자 성장 → 사이클·일반.
	 * stakeRatio: 상장 자회사 지분 시가 ÷ 시가총액(지주 성격 회사만, 없으면 null). operatingIncome: 최근 4분기 영업이익
	 */
	static String refine(String type, String code, String name, Double stakeRatio, Long operatingIncome) {
		if (type == null) {
			return null;
		}
		boolean financial = type.equals("BANK_INSURANCE") || type.equals("CAPITAL_MARKETS");
		if (financial && !code.equals("649")) {
			return type;
		}
		if (holdingLike(code, name) && stakeRatio != null && stakeRatio >= 0.5) {
			return "HOLDING";
		}
		if (financial || type.equals("HOLDING")) {
			return type;
		}
		return operatingIncome != null && operatingIncome < 0 && PRE_PROFIT_DIVISIONS.contains(division(code)) ? "PRE_PROFIT" : type;
	}

	/** 기업개황(company.json)을 캐시로 읽어 industryCode·industryDivision·companyType */
	static Map<String, Object> of(DartClient dart, String corpCode) {
		var company = dart.get("company", Map.of("corp_code", corpCode), true);
		String code = company.path("induty_code").asString("").strip();
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("industryCode", code.isEmpty() ? null : code);
		out.put("industryDivision", division(code));
		out.put("companyType", companyType(code, company.path("corp_name").asString(""), company.path("stock_code").asString("").strip()));
		return out;
	}
}
