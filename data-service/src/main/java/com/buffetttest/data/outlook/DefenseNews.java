package com.buffetttest.data.outlook;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.w3c.dom.Element;

/** 미국 국방부 뉴스 RSS: 모든 섹터 공통의 지정학 기사 */
final class DefenseNews implements OutlookSource {

	private static final String RSS = "https://www.war.gov/DesktopModules/ArticleCS/RSS.ashx?ContentType=1&Site=945&max=50"; // defense.gov에서 옮김

	/** 국방부 뉴스에서 고르는 지정학 키워드(낱말 단위) */
	static final List<String> GEO = List.of("Iran", "China", "Taiwan", "Russia", "Ukraine", "North Korea", "Korea", "Middle East",
			"Red Sea", "Hormuz", "Israel");

	@Override
	public List<OutlookQuery> queries(Sector sector, Window w) {
		return List.of(new OutlookQuery("US_DOD_NEWS", OutlookCall.of(RSS + "&asOf=" + w.to()).header("User-Agent", "Mozilla/5.0"),
				body -> rss(body, GEO, w)));
	}

	/** RSS에서 키워드(낱말 단위)가 제목·설명에 든 기사 */
	static List<Map<String, Object>> rss(String xml, List<String> keywords, Window w) {
		Pattern any = Pattern.compile("\\b(" + String.join("|", keywords) + ")\\b");
		List<Map<String, Object>> out = new ArrayList<>();
		try {
			for (Element e : Markup.elements(xml, "item")) {
				String title = Markup.tag(e, "title"), summary = Markup.text(Markup.tag(e, "description"), OutlookItems.EXCERPT);
				String at = ZonedDateTime.parse(Markup.tag(e, "pubDate"), DateTimeFormatter.RFC_1123_DATE_TIME).withZoneSameInstant(Window.KST).format(Window.SECONDS);
				if (w.has(at) && any.matcher(title + " " + summary).find()) {
					out.add(OutlookItems.item("US_DOD_NEWS", title, summary, at, Markup.tag(e, "link")));
				}
			}
		} catch (Exception ex) {
			throw new IllegalArgumentException("RSS 해석 실패", ex);
		}
		return out;
	}
}
