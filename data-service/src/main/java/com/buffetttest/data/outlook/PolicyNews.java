package com.buffetttest.data.outlook;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.w3c.dom.Element;

/** 정책브리핑 정책뉴스(공공데이터포털, 결정 기록 39절). 키가 없으면 건너뛴다 */
final class PolicyNews implements OutlookSource {

	// 정책브리핑 정책뉴스: 모든 섹터 공통 검색어 + 섹터 검색어. 제목·부제에서 띄어쓰기를 빼고 찾는다
	private static final List<String> COMMON = List.of("관세", "수출입동향", "수출동향", "환율");
	private static final DateTimeFormatter APPROVE = DateTimeFormatter.ofPattern("MM/dd/yyyy HH:mm:ss");

	private final DataPortal portal;

	PolicyNews(DataPortal portal) {
		this.portal = portal;
	}

	@Override
	public List<OutlookQuery> queries(Sector sector, Window w) {
		if (!portal.available()) {
			return List.of();
		}
		List<String> keywords = keywords(sector);
		return chunks(w).stream().map(c -> new OutlookQuery("KR_POLICY_NEWS",
				portal.call("/1371000/policyNewsService2/policyNewsList2", "&startDate=" + c.get(0) + "&endDate=" + c.get(1)),
				body -> policyNews(body, keywords, w))).toList();
	}

	/** 섹터 검색어 + 공통 검색어 */
	static List<String> keywords(Sector sector) {
		List<String> all = new ArrayList<>(sector.newsKeywords());
		all.addAll(COMMON);
		return all;
	}

	/** 정책뉴스 API는 한 번에 3일까지만 조회된다 */
	static List<List<String>> chunks(Window w) {
		List<List<String>> out = new ArrayList<>();
		LocalDate end = LocalDate.parse(w.to());
		for (LocalDate d = LocalDate.parse(w.from()); !d.isAfter(end); d = d.plusDays(3)) {
			LocalDate last = d.plusDays(2).isAfter(end) ? end : d.plusDays(2);
			out.add(List.of(d.format(DateTimeFormatter.BASIC_ISO_DATE), last.format(DateTimeFormatter.BASIC_ISO_DATE)));
		}
		return out;
	}

	/** 공공누리 1유형(출처 표시)만 쓴다. 승인 시각이 7일 창 안인 것만 */
	static List<Map<String, Object>> policyNews(String body, List<String> keywords, Window w) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Element e : Markup.elements(body, "NewsItem")) {
			String title = Markup.tag(e, "Title"), sub = Markup.tag(e, "SubTitle1");
			String heading = (title + sub + Markup.tag(e, "SubTitle2") + Markup.tag(e, "SubTitle3")).replace(" ", "");
			String at = LocalDateTime.parse(Markup.tag(e, "ApproveDate"), APPROVE).atOffset(Window.KST).format(Window.SECONDS);
			if (!"1".equals(Markup.tag(e, "KoglType")) || !w.has(at) || keywords.stream().noneMatch(k -> heading.contains(k.replace(" ", "")))) {
				continue;
			}
			String summary = ("[" + Markup.tag(e, "MinisterCode") + "] " + sub + " " + Markup.text(Markup.tag(e, "DataContents"), OutlookItems.EXCERPT)).replaceAll("\\s+", " ").trim();
			out.add(OutlookItems.item("KR_POLICY_NEWS", title, summary.length() <= OutlookItems.EXCERPT ? summary : summary.substring(0, OutlookItems.EXCERPT), at, Markup.tag(e, "OriginalUrl")));
		}
		return out;
	}
}
