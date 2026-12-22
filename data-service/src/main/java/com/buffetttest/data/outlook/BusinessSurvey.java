package com.buffetttest.data.outlook;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 한국은행 업종별 BSI(업황 실적·전망). BSI 업종이 없는 섹터이거나 키가 없으면 건너뛴다 */
final class BusinessSurvey implements OutlookSource {

	static final String ECOS_PAGE = "https://ecos.bok.or.kr/#/SearchStat";

	private final JsonMapper json;
	private final String url;
	private final String key;

	BusinessSurvey(JsonMapper json, String url, String key) {
		this.json = json;
		this.url = url;
		this.key = key;
	}

	@Override
	public List<OutlookQuery> queries(Sector sector, Window w) {
		if (sector.bsiIndustry() == null || key.isBlank()) {
			return List.of();
		}
		return List.of(query("512Y007", "AA", false, sector, w), query("512Y008", "BA", true, sector, w));
	}

	private OutlookQuery query(String table, String item, boolean outlook, Sector sector, Window w) {
		String month = w.to().substring(0, 7).replace("-", ""), start = LocalDate.parse(w.to()).minusMonths(4).toString().substring(0, 7).replace("-", "");
		String path = "/json/kr/1/100/" + table + "/M/" + start + "/" + month + "/" + item + "/" + sector.bsiIndustry();
		// 요청 기록에는 키 자리에 ECOS_KEY를 남기고, 실제 호출 때만 키를 넣는다
		return new OutlookQuery("ECOS_BSI", OutlookCall.of(url + "/StatisticSearch/ECOS_KEY" + path).url(url + "/StatisticSearch/" + key + path)
				// ECOS 오류(키 등)는 200으로 와서 보관 전에 거른다
				.check(body -> bsi(json.readTree(body), new Window(OffsetDateTime.now(Window.KST)), false)),
				body -> bsi(json.readTree(body), w, outlook));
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
		TreeMap<YearMonth, Integer> points = new TreeMap<>();
		String name = "";
		for (JsonNode r : body.path("StatisticSearch").path("row")) {
			YearMonth month = YearMonth.parse(r.path("TIME").asString(""), DateTimeFormatter.ofPattern("yyyyMM"));
			YearMonth released = outlook ? month.minusMonths(1) : month;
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
		YearMonth released = outlook ? last.getKey().minusMonths(1) : last.getKey();
		return List.of(OutlookItems.item("ECOS_BSI", "한국은행 업종별 BSI " + name + " " + last.getKey() + " 업황 " + (outlook ? "전망 " : "실적 ") + last.getValue()
				+ " (전월 대비 " + (diff >= 0 ? "+" : "") + diff + ")", null, released.atEndOfMonth().toString(), ECOS_PAGE));
	}
}
