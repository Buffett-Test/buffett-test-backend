package com.buffetttest.data.ecos;

import static org.springframework.http.HttpStatus.BAD_GATEWAY;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 스냅샷 선택 절 macroIndicators(E18). ECOS 응답은 ecos_raw에 남기고, 받은 시각을 가용 확인 시각(ARCHIVED_RESPONSE)으로 쓴다.
 * 받은 시각이 asOf 뒤면 STRICT에서 가용성을 확인할 수 없으므로 평가 서비스가 핵심 근거에서 뺀다.
 */
@RestController
public class MacroController {

	private static final ZoneOffset KST = ZoneOffset.ofHours(9);
	static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

	private final JdbcClient jdbc;
	private final RestClient http;
	private final JsonMapper json;
	private final String key;
	private final String url;

	MacroController(JdbcClient jdbc, JsonMapper json, @Value("${ecos.url}") String url, @Value("${ecos.key}") String key) {
		this.jdbc = jdbc;
		this.json = json;
		this.http = RestClient.create();
		this.url = url;
		this.key = key;
	}

	record Raw(String request, JsonNode body, OffsetDateTime fetchedAt) {}

	/** asOf 예: 2026-12-19T09:00:00+09:00 */
	@GetMapping("/v1/macro")
	public Map<String, Object> macro(@RequestParam OffsetDateTime asOf) throws InterruptedException {
		LocalDate day = asOf.atZoneSameInstant(KST).toLocalDate();
		Map<String, List<Map<String, String>>> got = new LinkedHashMap<>();
		List<Map<String, Object>> sources = new ArrayList<>();
		for (Macro.Series s : Macro.SERIES) {
			Raw raw = fetch(s, day);
			got.put(s.key(), rows(raw));
			String hash = sha256(raw.body().toString()).substring(0, 16);
			sources.add(obj("sourceId", "S" + (sources.size() + 1), "kind", "ECOS", "versionId", "ecos-" + s.stat() + "-" + hash,
					"series", s.name(), "availability", obj("availableBy", raw.fetchedAt().atZoneSameInstant(KST).format(SECONDS),
							"method", "ARCHIVED_RESPONSE", "recordRef", "records/ecos/" + raw.request())));
		}
		List<Map<String, Object>> items = Macro.items(got, day);
		// 항목마다 해당 시리즈 출처
		Map<String, Object> fieldSources = new LinkedHashMap<>();
		List<String> ids = new ArrayList<>();
		for (int i = 0; i < items.size(); i++) {
			for (Map<String, Object> src : sources) {
				if (src.get("series").equals(items.get(i).get("name"))) {
					fieldSources.put("/sections/macroIndicators/items/" + i, List.of(src.get("sourceId")));
					ids.add((String) src.get("sourceId"));
				}
			}
		}
		Map<String, Object> section = obj("evidenceId", "E18", "sourceIds", ids, "presence", items.isEmpty() ? "NOT_FOUND" : "PRESENT");
		section.put("items", items);
		sources.forEach(src -> src.remove("series"));
		return obj("asOf", asOf.format(SECONDS), "sources", sources.stream().filter(src -> ids.contains(src.get("sourceId"))).toList(),
				"fieldSources", fieldSources, "sections", Map.of("macroIndicators", section));
	}

	/** 기준일까지의 관측 구간을 받는다. 같은 요청은 다시 부르지 않는다 */
	private Raw fetch(Macro.Series s, LocalDate day) throws InterruptedException {
		return fetch(s, day, switch (s.cycle()) {
			case "D" -> day.minusDays(30);
			case "M" -> day.minusMonths(15);
			default -> day.minusYears(2);
		});
	}

	/** 공개 영역 시장 흐름(웹 화면 설계 5-3). 오늘(KST) 전 1년, 물가 상승률 계산에 1년을 더 받는다 */
	// 첫 방문자가 ECOS 응답(약 20초)을 기다리지 않게 매일 아침 그날 요청을 미리 받아 둔다
	@Scheduled(cron = "0 0 6 * * *", zone = "Asia/Seoul")
	@GetMapping("/v1/public/macro")
	public Map<String, Object> history() throws InterruptedException {
		LocalDate day = LocalDate.now(KST);
		Map<String, List<Map<String, String>>> got = new LinkedHashMap<>();
		Map<String, String> fetchedAt = new LinkedHashMap<>();
		for (Macro.Series s : Macro.SERIES) {
			Raw raw = fetch(s, day, day.minusYears(2));
			got.put(s.key(), rows(raw));
			fetchedAt.put(s.key(), raw.fetchedAt().atZoneSameInstant(KST).format(SECONDS));
		}
		List<Map<String, Object>> series = Macro.history(got, day).stream().map(m -> {
			Map<String, Object> out = new LinkedHashMap<>(m);
			out.put("fetchedAt", fetchedAt.get(m.get("key")));
			return out;
		}).toList();
		return obj("source", "한국은행 ECOS", "series", series);
	}

	private static List<Map<String, String>> rows(Raw raw) {
		List<Map<String, String>> rows = new ArrayList<>();
		for (JsonNode r : raw.body().path("StatisticSearch").path("row")) {
			rows.add(Map.of("TIME", r.path("TIME").asString(), "DATA_VALUE", r.path("DATA_VALUE").isNull() ? "" : r.path("DATA_VALUE").asString("")));
		}
		return rows;
	}

	private Raw fetch(Macro.Series s, LocalDate day, LocalDate start) throws InterruptedException {
		DateTimeFormatter f = switch (s.cycle()) {
			case "D" -> DateTimeFormatter.BASIC_ISO_DATE;
			case "M" -> DateTimeFormatter.ofPattern("yyyyMM");
			default -> null;
		};
		String from = f == null ? start.getYear() + "Q1" : start.format(f);
		String to = f == null ? day.getYear() + "Q4" : day.format(f);
		String request = String.join("/", s.stat(), s.cycle(), from, to, s.item());
		Raw saved = jdbc.sql("SELECT body::text, fetched_at FROM ecos_raw WHERE request = ?").param(request)
				.query((rs, i) -> new Raw(request, json.readTree(rs.getString(1)), rs.getObject(2, OffsetDateTime.class))).optional().orElse(null);
		if (saved != null) {
			return saved;
		}
		String body = http.get().uri(java.net.URI.create(url + "/StatisticSearch/" + key + "/json/kr/1/1000/" + request)).retrieve().body(String.class);
		Thread.sleep(150); // 연속 호출 간격
		JsonNode node = json.readTree(body);
		if (node.path("StatisticSearch").isMissingNode()) {
			// 요청 경로의 / 를 템플릿 변수로 넣으면 인코딩되어 ECOS가 HTML 오류를 준다. 키 오류 등. "해당하는 데이터가 없습니다"(INFO-200)는 빈 구간으로 본다
			if (!"INFO-200".equals(node.path("RESULT").path("CODE").asString(""))) {
				throw new ResponseStatusException(BAD_GATEWAY, "ECOS " + request + ": " + node.path("RESULT").path("MESSAGE").asString(""));
			}
			return new Raw(request, node, OffsetDateTime.now(KST));
		}
		return jdbc.sql("INSERT INTO ecos_raw (request, body) VALUES (?, ?::jsonb) RETURNING fetched_at").params(request, body)
				.query((rs, i) -> new Raw(request, node, rs.getObject(1, OffsetDateTime.class))).single();
	}

	private static Map<String, Object> obj(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private static String sha256(String s) {
		try {
			return String.format("%064x", new BigInteger(1, MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
