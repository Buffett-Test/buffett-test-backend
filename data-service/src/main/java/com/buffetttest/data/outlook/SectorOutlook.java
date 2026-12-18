package com.buffetttest.data.outlook;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import tools.jackson.databind.JsonNode;

/**
 * 스냅샷 선택 절 sectorOutlook(E19)의 항목 만들기. 국내 기사는 약관상 AI 입력으로 쓸 수 없어
 * 미국 연방관보·SEC 공시·국방부 뉴스·EIA 유가만 쓴다(결정 기록 38절). 요약하지 않고 원문 초록·발췌를 넣는다
 */
final class SectorOutlook {

	static final ZoneOffset KST = ZoneOffset.ofHours(9);
	static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");
	static final int EXCERPT = 1500;

	/** registerTerms: 연방관보 검색어, ciks: SEC EDGAR 기업 */
	record Topic(List<String> registerTerms, List<String> ciks) {}

	/** 모든 섹터 공통: 수출 통제(BIS)·관세(USTR)·제재(OFAC) 기관 문서와 대통령 문서(행정명령·포고). 낱말 검색은 본문 전체에 걸려 쓰지 않는다 */
	static final List<String> COMMON_AGENCIES = List.of("industry-and-security-bureau", "trade-representative-office-of-united-states",
			"foreign-assets-control-office");

	/** 국방부 뉴스에서 고르는 지정학 키워드(낱말 단위) */
	static final List<String> GEO = List.of("Iran", "China", "Taiwan", "Russia", "Ukraine", "North Korea", "Korea", "Middle East",
			"Red Sea", "Hormuz", "Israel");

	// SEC CIK: 엔비디아 1045810, 마이크론 723125, AMD 2488, 어플라이드머티리얼즈 6951, 애플 320193, 테슬라 1318605, 앨버말 915913,
	// GM 1467858, 포드 37996, 엑슨모빌 34088, 화이자 78003, 일라이릴리 59478, 록히드마틴 936468, 보잉 12927, 뉴코어 73309,
	// 마이크로소프트 789019, 알파벳 1652044, 메타 1326801, 넷플릭스 1065280, 아마존 1018724, 월마트 104169, 캐터필러 18230, JP모건 19617
	private static final List<String> CHIPS = List.of("1045810", "723125", "2488", "6951");
	private static final Map<String, Topic> TOPICS = Map.ofEntries(
			Map.entry("반도체", new Topic(List.of("semiconductor"), CHIPS)),
			Map.entry("반도체 장비·소재", new Topic(List.of("semiconductor"), CHIPS)),
			Map.entry("전자부품", new Topic(List.of("semiconductor"), List.of("1045810", "320193"))),
			Map.entry("디스플레이", new Topic(List.of("semiconductor"), List.of("320193"))),
			Map.entry("가전·휴대폰", new Topic(List.of("semiconductor"), List.of("320193"))),
			Map.entry("통신장비", new Topic(List.of("telecommunications equipment"), List.of("320193"))),
			Map.entry("2차전지", new Topic(List.of("lithium", "battery"), List.of("1318605", "915913"))),
			Map.entry("자동차·부품", new Topic(List.of("automobile"), List.of("1318605", "1467858", "37996"))),
			Map.entry("조선", new Topic(List.of("shipbuilding"), List.of())),
			Map.entry("운송·물류", new Topic(List.of("maritime"), List.of())),
			Map.entry("정유·에너지", new Topic(List.of("crude oil"), List.of("34088"))),
			Map.entry("화학", new Topic(List.of("petrochemical"), List.of("34088"))),
			Map.entry("전력·가스", new Topic(List.of("natural gas"), List.of())),
			Map.entry("전력기기·전선", new Topic(List.of("electric transmission"), List.of())),
			Map.entry("철강·비철금속", new Topic(List.of("steel"), List.of("73309"))),
			Map.entry("바이오", new Topic(List.of("drug"), List.of("78003", "59478"))),
			Map.entry("제약", new Topic(List.of("drug"), List.of("78003", "59478"))),
			Map.entry("의료기기", new Topic(List.of("medical device"), List.of())),
			Map.entry("방산·항공우주", new Topic(List.of("defense"), List.of("936468", "12927"))),
			Map.entry("소프트웨어·IT서비스", new Topic(List.of("artificial intelligence"), List.of("789019"))),
			Map.entry("인터넷·플랫폼", new Topic(List.of("artificial intelligence"), List.of("1652044", "1326801"))),
			Map.entry("게임", new Topic(List.of(), List.of("1326801"))),
			Map.entry("미디어·엔터", new Topic(List.of(), List.of("1065280"))),
			Map.entry("유통·상사", new Topic(List.of(), List.of("104169", "1018724"))),
			Map.entry("기계·로봇", new Topic(List.of(), List.of("18230"))),
			Map.entry("은행", new Topic(List.of(), List.of("19617"))),
			Map.entry("증권·자산운용", new Topic(List.of(), List.of("19617"))));

	private SectorOutlook() {}

	/** 섹터 전용 주제. 없으면 빈 주제(공통 주제만 본다) */
	static Topic topic(String sector) {
		return sector == null ? new Topic(List.of(), List.of()) : TOPICS.getOrDefault(sector, new Topic(List.of(), List.of()));
	}

	static Set<String> sectors() {
		Set<String> all = new java.util.TreeSet<>(TOPICS.keySet());
		all.addAll(BSI.keySet());
		all.addAll(NEWS.keySet());
		return all;
	}

	// 32절 섹터 → 한국은행 업종별 BSI 업종 코드(ECOS 512Y007·512Y008). 금융 업종은 BSI 조사 대상이 아니라 없다
	private static final Map<String, String> BSI = Map.ofEntries(
			Map.entry("반도체", "C2600"), Map.entry("반도체 장비·소재", "C2600"), Map.entry("전자부품", "C2600"), Map.entry("디스플레이", "C2600"),
			Map.entry("가전·휴대폰", "C2600"), Map.entry("통신장비", "C2600"),
			Map.entry("2차전지", "C2800"), Map.entry("전력기기·전선", "C2800"),
			Map.entry("자동차·부품", "C3000"), Map.entry("조선", "C3100"), Map.entry("방산·항공우주", "C3100"),
			Map.entry("정유·에너지", "C1900"), Map.entry("화학", "C2000"), Map.entry("화장품·생활용품", "C2000"),
			Map.entry("바이오", "C2100"), Map.entry("제약", "C2100"), Map.entry("의료기기", "C2700"),
			Map.entry("철강·비철금속", "C2400"), Map.entry("기계·로봇", "C2900"), Map.entry("음식료·담배", "C1000"),
			Map.entry("의류·레저·생활서비스", "C1400"), Map.entry("건설·건자재", "F4100"), Map.entry("유통·상사", "G4500"),
			Map.entry("운송·물류", "H4900"), Map.entry("전력·가스", "D3500"),
			Map.entry("소프트웨어·IT서비스", "J5800"), Map.entry("인터넷·플랫폼", "J5800"), Map.entry("게임", "J5800"),
			Map.entry("미디어·엔터", "J5800"), Map.entry("통신서비스", "J5800"));

	static final String ECOS_PAGE = "https://ecos.bok.or.kr/#/SearchStat";

	static String bsiIndustry(String sector) {
		return sector == null ? null : BSI.get(sector);
	}

	/**
	 * 업황 BSI 최근 달과 전월 비교. 한 달 조사(그달 실적·다음 달 전망)는 그달 말에 발표되므로 발표 달 다음 달 1일이
	 * 마감 전날 이하인 것만 쓴다. publishedAt은 발표 달 말일(실제 발표는 보통 말일 며칠 전)
	 */
	// ponytail: 발표일을 달 말일로 근사. 정확한 발표 일정이 필요하면 한국은행 공표 일정을 받아 쓴다
	static List<Map<String, Object>> bsi(JsonNode body, Window w, boolean outlook) {
		if (body.path("StatisticSearch").isMissingNode()) {
			if ("INFO-200".equals(body.path("RESULT").path("CODE").asString(""))) {
				return List.of(); // 해당 데이터 없음
			}
			throw new IllegalStateException("ECOS " + body.path("RESULT").path("CODE").asString(""));
		}
		TreeMap<java.time.YearMonth, Integer> points = new TreeMap<>();
		String name = "";
		for (JsonNode r : body.path("StatisticSearch").path("row")) {
			java.time.YearMonth month = java.time.YearMonth.parse(r.path("TIME").asString(""), java.time.format.DateTimeFormatter.ofPattern("yyyyMM"));
			java.time.YearMonth released = outlook ? month.minusMonths(1) : month;
			String value = r.path("DATA_VALUE").asString("");
			if (!value.isBlank() && released.plusMonths(1).atDay(1).toString().compareTo(w.to()) <= 0) {
				points.put(month, Integer.parseInt(value));
				name = r.path("ITEM_NAME2").asString("").trim();
			}
		}
		if (points.size() < 2) {
			return List.of();
		}
		var last = points.lastEntry();
		int diff = last.getValue() - points.lowerEntry(last.getKey()).getValue();
		java.time.YearMonth released = outlook ? last.getKey().minusMonths(1) : last.getKey();
		return List.of(item("ECOS_BSI", "한국은행 업종별 BSI " + name + " " + last.getKey() + " 업황 " + (outlook ? "전망 " : "실적 ") + last.getValue()
				+ " (전월 대비 " + (diff >= 0 ? "+" : "") + diff + ")", null, released.atEndOfMonth().toString(), ECOS_PAGE));
	}

	/** asOf 직전 7일. 날짜만 있는 자료(관보)는 asOf 날짜 전날까지, 시각이 있는 자료는 asOf 전까지 */
	record Window(OffsetDateTime asOf) {
		String from() {
			return asOf.atZoneSameInstant(KST).toLocalDate().minusDays(7).toString();
		}

		String to() {
			return asOf.atZoneSameInstant(KST).toLocalDate().minusDays(1).toString();
		}

		boolean has(String publishedAt) {
			if (publishedAt.length() == 10) {
				return publishedAt.compareTo(from()) >= 0 && publishedAt.compareTo(to()) <= 0;
			}
			OffsetDateTime t = OffsetDateTime.parse(publishedAt);
			return !t.isBefore(asOf.minusDays(7)) && t.isBefore(asOf);
		}
	}

	// ponytail: 제목 패턴으로 거르는 근사. 기념일·사면 말고 다른 의례 문서가 섞이면 패턴을 늘린다
	private static final Pattern CEREMONIAL = Pattern.compile("(Day|Week|Month), \\d{4}$|Pardon|Renaming");

	/** term이 있으면 제목·초록에 그 낱말(복수형 포함)이 든 문서만. 관보 낱말 검색은 본문 전체에 걸려 잡음이 많다 */
	static List<Map<String, Object>> register(JsonNode body, Window w, String term) {
		Pattern word = term == null ? null : Pattern.compile("(?i)\\b" + Pattern.quote(term));
		List<Map<String, Object>> out = new ArrayList<>();
		for (JsonNode r : body.path("results")) {
			String date = r.path("publication_date").asString(""), title = r.path("title").asString("");
			String summary = r.path("abstract").isNull() ? null : r.path("abstract").asString(null);
			if (!w.has(date) || CEREMONIAL.matcher(title).find() || word != null && !word.matcher(title + " " + summary).find()) {
				continue;
			}
			out.add(item("US_FEDERAL_REGISTER", title, summary, date, r.path("html_url").asString("")));
		}
		return out;
	}

	private static final Map<String, String> ITEMS = Map.of("2.02", "실적 발표", "7.01", "공정 공시", "8.01", "기타 주요 사항");

	/** 8-K 가운데 실적 발표(2.02)·공정 공시(7.01)·기타 주요 사항(8.01). summary는 첨부 보도자료 발췌로 나중에 채운다 */
	static List<Map<String, Object>> filings(JsonNode body, String cik, Window w) {
		String name = body.path("name").asString("");
		JsonNode r = body.path("filings").path("recent");
		List<Map<String, Object>> out = new ArrayList<>();
		for (int i = 0; i < r.path("form").size(); i++) {
			if (!r.path("form").get(i).asString("").equals("8-K")) {
				continue;
			}
			List<String> kinds = new ArrayList<>();
			for (String code : r.path("items").get(i).asString("").split(",")) {
				if (ITEMS.containsKey(code.trim())) {
					kinds.add(ITEMS.get(code.trim()) + "(" + code.trim() + ")");
				}
			}
			String at = OffsetDateTime.parse(r.path("acceptanceDateTime").get(i).asString("")).atZoneSameInstant(KST).format(SECONDS);
			if (kinds.isEmpty() || !w.has(at)) {
				continue;
			}
			String folder = "https://www.sec.gov/Archives/edgar/data/" + cik + "/" + r.path("accessionNumber").get(i).asString("").replace("-", "") + "/";
			Map<String, Object> it = item("SEC_FILING", name + " 8-K: " + String.join(", ", kinds), null, at,
					folder + r.path("primaryDocument").get(i).asString(""));
			it.put("folder", folder);
			out.add(it);
		}
		return out;
	}

	// ponytail: 파일 이름으로 고르는 근사(index.json에 문서 종류가 없다). ex99·press·pr 이름이 아니면 고르지 않는다
	private static final Pattern RELEASE = Pattern.compile("(?i).*(ex-?_?99\\d*|press|pr\\d*)\\.htm");

	/** 공시 폴더의 index.json에서 첨부 보도자료(EX-99) 파일 이름. 본문·R 페이지·색인은 제외 */
	static String exhibit(JsonNode index, String primary) {
		for (JsonNode f : index.path("directory").path("item")) {
			String name = f.path("name").asString("");
			if (!name.equals(primary) && !name.matches("(?i)R\\d+\\.htm|.*index.*") && RELEASE.matcher(name).matches()) {
				return name;
			}
		}
		return null;
	}

	private static final Pattern NUMERIC = Pattern.compile("&#(?:(\\d+)|x([0-9a-fA-F]+));");

	/** HTML에서 글자만 남겨 max자까지 */
	static String text(String html, int max) {
		String t = html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ").replaceAll("<[^>]+>", " ")
				.replace("&nbsp;", " ").replace("&#160;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
				.replace("&quot;", "\"");
		t = NUMERIC.matcher(t).replaceAll(m -> java.util.regex.Matcher.quoteReplacement(
				Character.toString(m.group(1) != null ? Integer.parseInt(m.group(1)) : Integer.parseInt(m.group(2), 16)))); // $ 같은 문자도 그대로
		t = t.replace("\u00a0", " ").replaceAll("\\s+", " ").trim();
		return t.length() <= max ? t : t.substring(0, max).trim();
	}

	/** RSS에서 키워드(낱말 단위)가 제목·설명에 든 기사 */
	static List<Map<String, Object>> rss(String xml, List<String> keywords, Window w) {
		Pattern any = Pattern.compile("\\b(" + String.join("|", keywords) + ")\\b");
		List<Map<String, Object>> out = new ArrayList<>();
		try {
			for (Element e : xml(xml, "item")) {
				String title = tag(e, "title"), summary = text(tag(e, "description"), EXCERPT);
				String at = ZonedDateTime.parse(tag(e, "pubDate"), DateTimeFormatter.RFC_1123_DATE_TIME).withZoneSameInstant(KST).format(SECONDS);
				if (w.has(at) && any.matcher(title + " " + summary).find()) {
					out.add(item("US_DOD_NEWS", title, summary, at, tag(e, "link")));
				}
			}
		} catch (Exception ex) {
			throw new IllegalArgumentException("RSS 해석 실패", ex);
		}
		return out;
	}

	/** 외부에서 받은 XML이라 DOCTYPE을 막는다 */
	private static List<Element> xml(String xml, String tag) {
		try {
			DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
			f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
			NodeList l = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.strip().getBytes(StandardCharsets.UTF_8))).getElementsByTagName(tag);
			List<Element> out = new ArrayList<>();
			for (int i = 0; i < l.getLength(); i++) {
				out.add((Element) l.item(i));
			}
			return out;
		} catch (Exception ex) {
			throw new IllegalArgumentException("XML 해석 실패", ex);
		}
	}

	// 정책브리핑 정책뉴스: 모든 섹터 공통 검색어 + 섹터 검색어. 제목·부제에서 띄어쓰기를 빼고 찾는다
	private static final List<String> NEWS_COMMON = List.of("관세", "수출입동향", "수출동향", "환율");
	private static final Map<String, List<String>> NEWS = Map.ofEntries(
			Map.entry("반도체", List.of("반도체", "HBM", "파운드리")), Map.entry("반도체 장비·소재", List.of("반도체", "소부장", "소재·부품")),
			Map.entry("전자부품", List.of("반도체", "전자부품", "MLCC", "기판")), Map.entry("디스플레이", List.of("디스플레이", "OLED")),
			Map.entry("가전·휴대폰", List.of("가전", "스마트폰", "휴대폰")), Map.entry("통신장비", List.of("6G", "5G", "통신장비")),
			Map.entry("2차전지", List.of("배터리", "이차전지", "2차전지", "리튬")), Map.entry("자동차·부품", List.of("자동차", "전기차", "자율주행", "수소차")),
			Map.entry("조선", List.of("조선", "선박", "LNG선")), Map.entry("운송·물류", List.of("물류", "항만", "해운", "항공")),
			Map.entry("정유·에너지", List.of("석유", "정유", "원유", "에너지")), Map.entry("화학", List.of("석유화학", "화학")),
			Map.entry("전력·가스", List.of("전력", "가스", "전기요금", "원전")), Map.entry("전력기기·전선", List.of("전력망", "송전", "변압기", "원전")),
			Map.entry("철강·비철금속", List.of("철강", "비철", "알루미늄", "구리")), Map.entry("바이오", List.of("바이오", "신약", "의약품")),
			Map.entry("제약", List.of("제약", "신약", "의약품", "약가")), Map.entry("의료기기", List.of("의료기기", "디지털헬스")),
			Map.entry("방산·항공우주", List.of("방산", "방위산업", "국방", "우주")),
			Map.entry("소프트웨어·IT서비스", List.of("인공지능", "AI", "소프트웨어", "클라우드", "데이터센터")),
			Map.entry("인터넷·플랫폼", List.of("플랫폼", "인공지능", "AI")), Map.entry("게임", List.of("게임")),
			Map.entry("미디어·엔터", List.of("콘텐츠", "K-팝", "방송", "영화", "한류")), Map.entry("유통·상사", List.of("유통", "소비", "물가", "온라인쇼핑")),
			Map.entry("기계·로봇", List.of("로봇", "기계", "공작기계")), Map.entry("은행", List.of("금리", "대출", "은행", "가계부채")),
			Map.entry("증권·자산운용", List.of("증시", "자본시장", "주식", "공매도", "펀드")), Map.entry("보험", List.of("보험")),
			Map.entry("음식료·담배", List.of("식품", "K-푸드", "농식품", "담배")), Map.entry("화장품·생활용품", List.of("화장품", "K-뷰티")),
			Map.entry("건설·건자재", List.of("건설", "주택", "부동산", "SOC")), Map.entry("의류·레저·생활서비스", List.of("관광", "패션", "레저")),
			Map.entry("통신서비스", List.of("통신", "요금제", "5G")));

	/** 섹터 검색어 + 공통 검색어 */
	static List<String> newsKeywords(String sector) {
		List<String> all = new ArrayList<>(sector == null ? List.of() : NEWS.getOrDefault(sector, List.of()));
		all.addAll(NEWS_COMMON);
		return all;
	}

	/** 정책뉴스 API는 한 번에 3일까지만 조회된다 */
	static List<List<String>> newsChunks(Window w) {
		List<List<String>> out = new ArrayList<>();
		java.time.LocalDate end = java.time.LocalDate.parse(w.to());
		for (java.time.LocalDate d = java.time.LocalDate.parse(w.from()); !d.isAfter(end); d = d.plusDays(3)) {
			java.time.LocalDate last = d.plusDays(2).isAfter(end) ? end : d.plusDays(2);
			out.add(List.of(d.format(DateTimeFormatter.BASIC_ISO_DATE), last.format(DateTimeFormatter.BASIC_ISO_DATE)));
		}
		return out;
	}

	private static final DateTimeFormatter APPROVE = DateTimeFormatter.ofPattern("MM/dd/yyyy HH:mm:ss");

	/** 공공누리 1유형(출처 표시)만 쓴다. 승인 시각이 7일 창 안인 것만 */
	static List<Map<String, Object>> policyNews(String body, List<String> keywords, Window w) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Element e : xml(body, "NewsItem")) {
			String title = tag(e, "Title"), sub = tag(e, "SubTitle1");
			String heading = (title + sub + tag(e, "SubTitle2") + tag(e, "SubTitle3")).replace(" ", "");
			String at = java.time.LocalDateTime.parse(tag(e, "ApproveDate"), APPROVE).atOffset(KST).format(SECONDS);
			if (!"1".equals(tag(e, "KoglType")) || !w.has(at) || keywords.stream().noneMatch(k -> heading.contains(k.replace(" ", "")))) {
				continue;
			}
			String summary = ("[" + tag(e, "MinisterCode") + "] " + sub + " " + text(tag(e, "DataContents"), EXCERPT)).replaceAll("\\s+", " ").trim();
			out.add(item("KR_POLICY_NEWS", title, summary.length() <= EXCERPT ? summary : summary.substring(0, EXCERPT), at, tag(e, "OriginalUrl")));
		}
		return out;
	}

	static final String CUSTOMS_PAGE = "https://tradedata.go.kr";

	// 관세청 수출 주요품목 10일 단위(itemUsdAmt01~10)와 섹터 대응. 10개 품목뿐이라 없는 섹터가 많다
	private static final Map<String, Integer> TEN_DAY_NAMES = new LinkedHashMap<>();
	static {
		String[] names = {"반도체", "철강제품", "승용차", "석유제품", "무선통신기기", "선박", "자동차부품", "컴퓨터주변기기", "정밀기기", "가전제품"};
		for (int i = 0; i < names.length; i++) {
			TEN_DAY_NAMES.put(names[i], i + 1);
		}
	}
	private static final Map<String, List<String>> TEN_DAY = Map.ofEntries(
			Map.entry("반도체", List.of("반도체")), Map.entry("반도체 장비·소재", List.of("반도체")), Map.entry("전자부품", List.of("반도체", "컴퓨터주변기기")),
			Map.entry("철강·비철금속", List.of("철강제품")), Map.entry("자동차·부품", List.of("승용차", "자동차부품")), Map.entry("정유·에너지", List.of("석유제품")),
			Map.entry("가전·휴대폰", List.of("무선통신기기", "가전제품")), Map.entry("통신장비", List.of("무선통신기기")), Map.entry("조선", List.of("선박")),
			Map.entry("의료기기", List.of("정밀기기")));

	static List<String> tenDayFields(String sector) {
		return sector == null ? List.of() : TEN_DAY.getOrDefault(sector, List.of());
	}

	/**
	 * 월 누계(1~10일, 1~20일, 1~말일)를 전년 같은 구간과 비교. 구간 끝 다음 날 공개되므로 구간 끝+2일이 마감 전날 이하인 것만
	 */
	// ponytail: 공개일을 구간 끝+2일로 근사(실제는 다음 영업일 오전). 휴일이 끼면 늦게 잡힐 뿐 미래 자료는 섞이지 않는다
	static List<Map<String, Object>> tenDayExports(String body, List<String> names, Window w) {
		Map<String, Element> byPeriod = new TreeMap<>();
		for (Element e : xml(body, "item")) {
			java.time.YearMonth m = java.time.YearMonth.parse(tag(e, "priodMon"), DateTimeFormatter.ofPattern("yyyyMM"));
			String dt = tag(e, "priodDt");
			int endDay = Integer.parseInt(dt.substring(dt.indexOf('~') + 1));
			if (m.atDay(endDay).plusDays(2).toString().compareTo(w.to()) <= 0) {
				byPeriod.put(m + "|" + (endDay == m.lengthOfMonth() ? "말" : String.valueOf(endDay)) + "|" + m.atDay(endDay), e);
			}
		}
		if (byPeriod.isEmpty()) {
			return List.of();
		}
		String latest = ((TreeMap<String, Element>) byPeriod).lastKey();
		String[] k = latest.split("\\|");
		java.time.YearMonth m = java.time.YearMonth.parse(k[0]);
		String prefix = m.minusYears(1) + "|" + k[1] + "|";
		Element now = byPeriod.get(latest), before = byPeriod.entrySet().stream().filter(x -> x.getKey().startsWith(prefix)).map(Map.Entry::getValue)
				.findFirst().orElse(null);
		List<Map<String, Object>> out = new ArrayList<>();
		for (String name : names) {
			String field = String.format("itemUsdAmt%02d", TEN_DAY_NAMES.get(name));
			BigDecimal v = new BigDecimal(tag(now, field).replace(",", ""));
			String title = "관세청 " + name + " 수출 " + m + " 1~" + k[2].substring(8).replaceFirst("^0", "") + "일 " + eok(v.multiply(BigDecimal.valueOf(1000)));
			if (before != null) {
				title += " (전년 같은 기간 대비 " + pct(v, new BigDecimal(tag(before, field).replace(",", ""))) + ")";
			}
			out.add(item("KR_CUSTOMS_EXPORT", title, null, k[2], CUSTOMS_PAGE));
		}
		return out;
	}

	// 관세청 품목별 수출입실적(월 확정치)으로 10일 단위에 없는 섹터를 채운다
	private static final Map<String, List<Map.Entry<String, String>>> HS = Map.ofEntries(
			Map.entry("2차전지", List.of(Map.entry("850760", "리튬이온 축전지"))), Map.entry("화장품·생활용품", List.of(Map.entry("3304", "화장품"))),
			Map.entry("제약", List.of(Map.entry("3004", "의약품"))), Map.entry("바이오", List.of(Map.entry("3002", "바이오의약품·백신"))),
			Map.entry("디스플레이", List.of(Map.entry("8524", "평판디스플레이 모듈"))),
			Map.entry("전력기기·전선", List.of(Map.entry("8504", "변압기"), Map.entry("8544", "전선"))),
			Map.entry("방산·항공우주", List.of(Map.entry("8710", "전차·장갑차"))));

	static List<Map.Entry<String, String>> hsCodes(String sector) {
		return sector == null ? List.of() : HS.getOrDefault(sector, List.of());
	}

	/** 월 확정치는 다음 달 15일 무렵 공개된다. 그 날이 마감 전날 이하인 최신 달(yyyyMM) */
	// ponytail: 공개일을 다음 달 15일로 근사. 실제 공개가 늦으면 빈 응답이라 항목이 빠질 뿐이다
	static String hsMonth(Window w) {
		java.time.YearMonth m = java.time.YearMonth.parse(w.to().substring(0, 7));
		while (m.plusMonths(1).atDay(15).toString().compareTo(w.to()) > 0) {
			m = m.minusMonths(1);
		}
		return m.format(DateTimeFormatter.ofPattern("yyyyMM"));
	}

	/** 그 달 HS 세부 품목 수출액 합(총계 행 제외)을 전년 같은 달과 비교 */
	static List<Map<String, Object>> hsExport(String now, String lastYear, String name, String hs, String month) {
		BigDecimal v = hsSum(now), before = hsSum(lastYear);
		if (v.signum() == 0) {
			return List.of();
		}
		java.time.YearMonth m = java.time.YearMonth.parse(month, DateTimeFormatter.ofPattern("yyyyMM"));
		String title = "관세청 " + name + "(HS " + hs + ") 수출 " + m + " " + eok(v) + (before.signum() == 0 ? "" : " (전년 같은 달 대비 " + pct(v, before) + ")");
		return List.of(item("KR_CUSTOMS_EXPORT", title, null, m.plusMonths(1).atDay(15).toString(), CUSTOMS_PAGE));
	}

	private static BigDecimal hsSum(String body) {
		return xml(body, "item").stream().filter(e -> !tag(e, "year").equals("총계")).map(e -> new BigDecimal(tag(e, "expDlr").isBlank() ? "0" : tag(e, "expDlr")))
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/** 달러 → "12.1억 달러" */
	private static String eok(BigDecimal dollars) {
		return dollars.divide(BigDecimal.valueOf(100_000_000), 1, RoundingMode.HALF_UP) + "억 달러";
	}

	private static String pct(BigDecimal now, BigDecimal before) {
		BigDecimal p = now.subtract(before).multiply(BigDecimal.valueOf(100)).divide(before, 1, RoundingMode.HALF_UP);
		return (p.signum() >= 0 ? "+" : "") + p + "%";
	}

	private static String tag(Element e, String name) {
		NodeList l = e.getElementsByTagName(name);
		return l.getLength() == 0 ? "" : l.item(0).getTextContent().strip();
	}

	private static final Map<String, String> OIL = Map.of("RWTC", "WTI", "RBRTE", "브렌트");

	/** EIA 주간 현물가. 계열마다 asOf 전 최신 주와 전주 대비 변화율 */
	static List<Map<String, Object>> oil(JsonNode body, Window w) {
		Map<String, TreeMap<String, BigDecimal>> bySeries = new LinkedHashMap<>();
		OIL.keySet().stream().sorted(java.util.Comparator.reverseOrder()).forEach(s -> bySeries.put(s, new TreeMap<>())); // RWTC, RBRTE 순
		for (JsonNode d : body.path("response").path("data")) {
			String period = d.path("period").asString("");
			// 주간 현물가는 다음 주 수요일에 공개되므로 마감(토) 시점에 확실히 공개된 것은 8일 전 주까지
			if (OIL.containsKey(d.path("series").asString("")) && period.compareTo(w.from()) < 0) {
				bySeries.get(d.path("series").asString("")).put(period, new BigDecimal(d.path("value").asString()));
			}
		}
		List<Map<String, Object>> out = new ArrayList<>();
		bySeries.forEach((series, points) -> {
			if (points.size() < 2) {
				return;
			}
			var last = points.lastEntry();
			BigDecimal prev = points.lowerEntry(last.getKey()).getValue();
			BigDecimal pct = last.getValue().subtract(prev).multiply(BigDecimal.valueOf(100)).divide(prev, 1, RoundingMode.HALF_UP);
			out.add(item("EIA_PRICE", OIL.get(series) + " 현물 주간 평균 " + last.getValue().setScale(1, RoundingMode.HALF_UP) + "달러/배럴 (전주 대비 "
					+ pct + "%)", null, last.getKey(), "https://www.eia.gov/dnav/pet/pet_pri_spt_s1_w.htm"));
		});
		return out;
	}

	/** 같은 문서(링크·제목)는 하나만, 최신순 */
	static List<Map<String, Object>> merge(List<Map<String, Object>> items) {
		Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
		items.forEach(it -> byKey.putIfAbsent(it.get("url") + "|" + it.get("title"), it));
		List<Map<String, Object>> out = new ArrayList<>(byKey.values());
		out.sort(java.util.Comparator.comparing((Map<String, Object> it) -> (String) it.get("publishedAt")).reversed());
		return out;
	}

	/** null인 summary는 넣지 않는다 */
	static Map<String, Object> item(String kind, String title, String summary, String publishedAt, String url) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("kind", kind);
		m.put("title", title);
		if (summary != null && !summary.isBlank()) {
			m.put("summary", summary);
		}
		m.put("publishedAt", publishedAt);
		m.put("url", url);
		return m;
	}
}
