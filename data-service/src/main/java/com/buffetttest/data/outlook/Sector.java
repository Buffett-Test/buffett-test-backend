package com.buffetttest.data.outlook;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 32절 섹터 하나가 업종 동향(E19)에서 찾아볼 것. 섹터를 더하거나 고칠 때는 아래 표의 한 줄만 바꾼다
 *
 * @param bsiIndustry 한국은행 업종별 BSI 업종 코드(ECOS 512Y007·512Y008). 금융 업종은 조사 대상이 아니라 null
 * @param registerTerms 연방관보 검색어
 * @param ciks SEC EDGAR 기업
 * @param newsKeywords 정책브리핑 정책뉴스 검색어
 * @param tenDayExports 관세청 10일 단위 수출 품목. 10개 품목뿐이라 없는 섹터가 많다
 * @param monthlyExports 관세청 품목별 월간 수출(월 확정치). 10일 단위에 없는 섹터를 채운다
 */
record Sector(String name, String bsiIndustry, List<String> registerTerms, List<String> ciks, List<String> newsKeywords,
		List<String> tenDayExports, List<Hs> monthlyExports) {

	/** HS 품목 코드와 이름 */
	record Hs(String code, String name) {}

	// SEC CIK: 엔비디아 1045810, 마이크론 723125, AMD 2488, 어플라이드머티리얼즈 6951, 애플 320193, 테슬라 1318605, 앨버말 915913,
	// GM 1467858, 포드 37996, 엑슨모빌 34088, 화이자 78003, 일라이릴리 59478, 록히드마틴 936468, 보잉 12927, 뉴코어 73309,
	// 마이크로소프트 789019, 알파벳 1652044, 메타 1326801, 넷플릭스 1065280, 아마존 1018724, 월마트 104169, 캐터필러 18230, JP모건 19617
	private static final List<String> CHIPS = List.of("1045810", "723125", "2488", "6951");

	// 이름, BSI 업종, 관보 검색어, SEC 기업 / 정책뉴스 검색어, 10일 수출 품목, HS 품목
	private static final Map<String, Sector> ALL = Stream.of(
			new Sector("반도체", "C2600", List.of("semiconductor"), CHIPS,
					List.of("반도체", "HBM", "파운드리"), List.of("반도체"), List.of()),
			new Sector("반도체 장비·소재", "C2600", List.of("semiconductor"), CHIPS,
					List.of("반도체", "소부장", "소재·부품"), List.of("반도체"), List.of()),
			new Sector("전자부품", "C2600", List.of("semiconductor"), List.of("1045810", "320193"),
					List.of("반도체", "전자부품", "MLCC", "기판"), List.of("반도체", "컴퓨터주변기기"), List.of()),
			new Sector("디스플레이", "C2600", List.of("semiconductor"), List.of("320193"),
					List.of("디스플레이", "OLED"), List.of(), List.of(new Hs("8524", "평판디스플레이 모듈"))),
			new Sector("가전·휴대폰", "C2600", List.of("semiconductor"), List.of("320193"),
					List.of("가전", "스마트폰", "휴대폰"), List.of("무선통신기기", "가전제품"), List.of()),
			new Sector("통신장비", "C2600", List.of("telecommunications equipment"), List.of("320193"),
					List.of("6G", "5G", "통신장비"), List.of("무선통신기기"), List.of()),
			new Sector("2차전지", "C2800", List.of("lithium", "battery"), List.of("1318605", "915913"),
					List.of("배터리", "이차전지", "2차전지", "리튬"), List.of(), List.of(new Hs("850760", "리튬이온 축전지"))),
			new Sector("자동차·부품", "C3000", List.of("automobile"), List.of("1318605", "1467858", "37996"),
					List.of("자동차", "전기차", "자율주행", "수소차"), List.of("승용차", "자동차부품"), List.of()),
			new Sector("조선", "C3100", List.of("shipbuilding"), List.of(),
					List.of("조선", "선박", "LNG선"), List.of("선박"), List.of()),
			new Sector("운송·물류", "H4900", List.of("maritime"), List.of(),
					List.of("물류", "항만", "해운", "항공"), List.of(), List.of()),
			new Sector("정유·에너지", "C1900", List.of("crude oil"), List.of("34088"),
					List.of("석유", "정유", "원유", "에너지"), List.of("석유제품"), List.of()),
			new Sector("화학", "C2000", List.of("petrochemical"), List.of("34088"),
					List.of("석유화학", "화학"), List.of(), List.of()),
			new Sector("전력·가스", "D3500", List.of("natural gas"), List.of(),
					List.of("전력", "가스", "전기요금", "원전"), List.of(), List.of()),
			new Sector("전력기기·전선", "C2800", List.of("electric transmission"), List.of(),
					List.of("전력망", "송전", "변압기", "원전"), List.of(), List.of(new Hs("8504", "변압기"), new Hs("8544", "전선"))),
			new Sector("철강·비철금속", "C2400", List.of("steel"), List.of("73309"),
					List.of("철강", "비철", "알루미늄", "구리"), List.of("철강제품"), List.of()),
			new Sector("바이오", "C2100", List.of("drug"), List.of("78003", "59478"),
					List.of("바이오", "신약", "의약품"), List.of(), List.of(new Hs("3002", "바이오의약품·백신"))),
			new Sector("제약", "C2100", List.of("drug"), List.of("78003", "59478"),
					List.of("제약", "신약", "의약품", "약가"), List.of(), List.of(new Hs("3004", "의약품"))),
			new Sector("의료기기", "C2700", List.of("medical device"), List.of(),
					List.of("의료기기", "디지털헬스"), List.of("정밀기기"), List.of()),
			new Sector("방산·항공우주", "C3100", List.of("defense"), List.of("936468", "12927"),
					List.of("방산", "방위산업", "국방", "우주"), List.of(), List.of(new Hs("8710", "전차·장갑차"))),
			new Sector("소프트웨어·IT서비스", "J5800", List.of("artificial intelligence"), List.of("789019"),
					List.of("인공지능", "AI", "소프트웨어", "클라우드", "데이터센터"), List.of(), List.of()),
			new Sector("인터넷·플랫폼", "J5800", List.of("artificial intelligence"), List.of("1652044", "1326801"),
					List.of("플랫폼", "인공지능", "AI"), List.of(), List.of()),
			new Sector("게임", "J5800", List.of(), List.of("1326801"),
					List.of("게임"), List.of(), List.of()),
			new Sector("미디어·엔터", "J5800", List.of(), List.of("1065280"),
					List.of("콘텐츠", "K-팝", "방송", "영화", "한류"), List.of(), List.of()),
			new Sector("유통·상사", "G4500", List.of(), List.of("104169", "1018724"),
					List.of("유통", "소비", "물가", "온라인쇼핑"), List.of(), List.of()),
			new Sector("기계·로봇", "C2900", List.of(), List.of("18230"),
					List.of("로봇", "기계", "공작기계"), List.of(), List.of()),
			new Sector("은행", null, List.of(), List.of("19617"),
					List.of("금리", "대출", "은행", "가계부채"), List.of(), List.of()),
			new Sector("증권·자산운용", null, List.of(), List.of("19617"),
					List.of("증시", "자본시장", "주식", "공매도", "펀드"), List.of(), List.of()),
			new Sector("보험", null, List.of(), List.of(),
					List.of("보험"), List.of(), List.of()),
			new Sector("음식료·담배", "C1000", List.of(), List.of(),
					List.of("식품", "K-푸드", "농식품", "담배"), List.of(), List.of()),
			new Sector("화장품·생활용품", "C2000", List.of(), List.of(),
					List.of("화장품", "K-뷰티"), List.of(), List.of(new Hs("3304", "화장품"))),
			new Sector("건설·건자재", "F4100", List.of(), List.of(),
					List.of("건설", "주택", "부동산", "SOC"), List.of(), List.of()),
			new Sector("의류·레저·생활서비스", "C1400", List.of(), List.of(),
					List.of("관광", "패션", "레저"), List.of(), List.of()),
			new Sector("통신서비스", "J5800", List.of(), List.of(),
					List.of("통신", "요금제", "5G"), List.of(), List.of()))
			.collect(Collectors.toUnmodifiableMap(Sector::name, Function.identity()));

	/** 섹터가 없거나(null) 표에 없으면 섹터 전용 항목이 없는 섹터(공통 항목만 본다) */
	static Sector of(String name) {
		return name != null && ALL.containsKey(name) ? ALL.get(name)
				: new Sector(name, null, List.of(), List.of(), List.of(), List.of(), List.of());
	}

	static Set<String> names() {
		return ALL.keySet();
	}
}
