package com.buffetttest.data.outlook;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 외부 호출 하나
 *
 * @param request 요청 기록(보관 키). 인증키를 넣지 않는다. 날짜 조건이 없는 피드는 주마다 따로 보관하려고 asOf를 붙인다
 * @param url 실제로 부르는 주소. 인증키가 들어갈 수 있어 기록·로그에 남기지 않는다
 * @param check 200으로 온 오류 응답이면 예외. 보관하면 다시 부르지 않으므로 보관 전에 거른다
 */
record OutlookCall(String request, String url, Map<String, String> headers, Consumer<String> check) {

	static OutlookCall of(String request) {
		return new OutlookCall(request, withoutAsOf(request), Map.of(), body -> {});
	}

	OutlookCall url(String url) {
		return new OutlookCall(request, url, headers, check);
	}

	OutlookCall header(String name, String value) {
		return new OutlookCall(request, url, Map.of(name, value), check);
	}

	OutlookCall check(Consumer<String> check) {
		return new OutlookCall(request, url, headers, check);
	}

	/** 스냅샷 출처에 적는 주소. 인증키가 없다 */
	String publicUrl() {
		return withoutAsOf(request);
	}

	static String withoutAsOf(String request) {
		return request.replaceAll("[?&]asOf=[^&]*", "");
	}

	static String enc(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
	}
}
