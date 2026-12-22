package com.buffetttest.data.dart;

import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.springframework.http.HttpStatus.BAD_GATEWAY;

/** OpenDART 호출. 000 응답과 원문 ZIP은 DB에 남기고, 같은 요청은 다시 부르지 않는다. */
@Component
public class DartClient {

	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final RestClient http;
	private final String key;
	int fetched; // 실제 호출 수 (요청마다 새로 세지 않는다. 수집 결과 표시용)

	DartClient(JdbcClient jdbc, JsonMapper json, @Value("${dart.url}") String url, @Value("${dart.key}") String key) {
		this.jdbc = jdbc;
		this.json = json;
		this.http = RestClient.builder().baseUrl(url).build();
		this.key = key;
	}

	/** 응답 JSON. 013(데이터 없음)은 list 없이 돌려주고 저장하지 않는다. 그 외 오류는 예외 */
	public JsonNode get(String endpoint, Map<String, String> params, boolean cache) {
		String request = endpoint + "?" + new TreeMap<>(params).entrySet().stream()
				.map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("&"));
		if (cache) {
			var hit = jdbc.sql("SELECT body::text FROM dart_raw WHERE request = ?").param(request).query(String.class).optional();
			if (hit.isPresent()) {
				return json.readTree(hit.get());
			}
		}
		String body = call(endpoint + ".json", params, String.class);
		JsonNode node = json.readTree(body);
		String status = node.path("status").asString();
		if ("000".equals(status) && cache) {
			jdbc.sql("""
					INSERT INTO dart_raw (request, corp_code, bsns_year, reprt_code, body) VALUES (?, ?, ?, ?, ?::jsonb)
					ON CONFLICT (request) DO NOTHING""")
					.params(request, params.get("corp_code"),
							params.containsKey("bsns_year") ? Integer.valueOf(params.get("bsns_year")) : null,
							params.get("reprt_code"), body)
					.update();
		} else if (!"000".equals(status) && !"013".equals(status)) {
			throw new ResponseStatusException(BAD_GATEWAY, "DART " + endpoint + " " + status + " " + node.path("message").asString());
		}
		return node;
	}

	/** 정기보고서의 한 항목. 받은 응답은 저장해 두고 다시 쓴다 */
	JsonNode periodic(String api, String corp, Reports.Period p) {
		return get(api, Map.of("corp_code", corp, "bsns_year", "" + p.year(), "reprt_code", p.reprtCode()), true);
	}

	/** 정기보고서 원문 ZIP */
	byte[] document(String rceptNo) {
		var hit = jdbc.sql("SELECT zip FROM dart_document WHERE rcept_no = ?").param(rceptNo).query(byte[].class).optional();
		if (hit.isPresent()) {
			return hit.get();
		}
		byte[] zip = zip("document.xml", Map.of("rcept_no", rceptNo));
		jdbc.sql("INSERT INTO dart_document (rcept_no, zip) VALUES (?, ?) ON CONFLICT DO NOTHING").params(rceptNo, zip).update();
		return zip;
	}

	/** 오류일 때 DART는 ZIP 대신 JSON·XML을 준다 */
	byte[] zip(String path, Map<String, String> params) {
		byte[] body = call(path, params, byte[].class);
		if (body.length < 2 || body[0] != 'P' || body[1] != 'K') {
			throw new ResponseStatusException(BAD_GATEWAY, "DART " + path + " ZIP 아님: " + new String(body, 0, Math.min(body.length, 200)));
		}
		return body;
	}

	private <T> T call(String path, Map<String, String> params, Class<T> type) {
		T body = http.get().uri(b -> {
			b.path("/" + path).queryParam("crtfc_key", key);
			params.forEach(b::queryParam);
			return b.build();
		}).retrieve().body(type);
		fetched++;
		try {
			Thread.sleep(200); // 데이터 소스 정리 3절 12: 연속 호출 간격
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return body;
	}

	/** 응답의 list를 문자열 맵 목록으로 */
	public static java.util.List<Map<String, String>> rows(JsonNode node) {
		java.util.List<Map<String, String>> out = new java.util.ArrayList<>();
		for (JsonNode r : node.path("list")) {
			Map<String, String> m = new java.util.LinkedHashMap<>();
			r.properties().forEach(e -> m.put(e.getKey(), e.getValue().asString()));
			out.add(m);
		}
		return out;
	}
}
