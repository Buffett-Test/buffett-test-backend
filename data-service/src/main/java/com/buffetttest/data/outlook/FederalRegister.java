package com.buffetttest.data.outlook;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 미국 연방관보: 섹터 검색어가 든 문서와 모든 섹터 공통의 기관·대통령 문서 */
final class FederalRegister implements OutlookSource {

	/** 모든 섹터 공통: 수출 통제(BIS)·관세(USTR)·제재(OFAC) 기관 문서와 대통령 문서(행정명령·포고). 낱말 검색은 본문 전체에 걸려 쓰지 않는다 */
	private static final List<String> COMMON_AGENCIES = List.of("industry-and-security-bureau", "trade-representative-office-of-united-states",
			"foreign-assets-control-office");

	// ponytail: 제목 패턴으로 거르는 근사. 기념일·사면 말고 다른 의례 문서가 섞이면 패턴을 늘린다
	private static final Pattern CEREMONIAL = Pattern.compile("(Day|Week|Month), \\d{4}$|Pardon|Renaming");

	private final JsonMapper json;

	FederalRegister(JsonMapper json) {
		this.json = json;
	}

	@Override
	public List<OutlookQuery> queries(Sector sector, Window w) {
		// 검색어(섹터 전용) → 제목·초록에 있는 것만. 기관·대통령 문서(공통)는 그대로
		List<OutlookQuery> out = new ArrayList<>();
		sector.registerTerms().forEach(term -> out.add(query("&conditions%5Bterm%5D=" + OutlookCall.enc(term), term, w)));
		out.add(query(COMMON_AGENCIES.stream().map(a -> "&conditions%5Bagencies%5D%5B%5D=" + a).reduce("", String::concat), null, w));
		out.add(query("&conditions%5Btype%5D%5B%5D=PRESDOCU", null, w));
		return out;
	}

	private OutlookQuery query(String condition, String term, Window w) {
		return new OutlookQuery("US_FEDERAL_REGISTER", OutlookCall.of(
				"https://www.federalregister.gov/api/v1/documents.json?per_page=50&order=newest" + condition
						+ "&conditions%5Bpublication_date%5D%5Bgte%5D=" + w.from() + "&conditions%5Bpublication_date%5D%5Blte%5D=" + w.to()),
				body -> register(json.readTree(body), w, term));
	}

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
			out.add(OutlookItems.item("US_FEDERAL_REGISTER", title, summary, date, r.path("html_url").asString("")));
		}
		return out;
	}
}
