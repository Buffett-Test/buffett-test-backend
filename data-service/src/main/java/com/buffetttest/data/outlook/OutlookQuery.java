package com.buffetttest.data.outlook;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 출처에 보낼 요청 하나와, 응답 본문을 항목으로 만드는 법. releaseDays는 publishedAt이 날짜뿐일 때 며칠 뒤 00:00부터
 * 공개된 것으로 볼지다. publishedAt이 공개일이면 1, 대상 기간의 끝이면 발표까지 걸리는 날만큼 더한다
 */
record OutlookQuery(String kind, OutlookCall call, Function<String, List<Map<String, Object>>> parse, int releaseDays) {

	OutlookQuery(String kind, OutlookCall call, Function<String, List<Map<String, Object>>> parse) {
		this(kind, call, parse, 1);
	}

	/** 항목이 모두 공개된 시각(KST): 가장 늦은 항목의 것 */
	String availableBy(List<Map<String, Object>> items) {
		return items.stream().map(it -> released((String) it.get("publishedAt"))).max(OffsetDateTime::compareTo).orElseThrow()
				.format(Window.SECONDS);
	}

	private OffsetDateTime released(String publishedAt) {
		return publishedAt.length() == 10 ? LocalDate.parse(publishedAt).plusDays(releaseDays).atStartOfDay().atOffset(Window.KST)
				: OffsetDateTime.parse(publishedAt).withOffsetSameInstant(Window.KST);
	}
}
