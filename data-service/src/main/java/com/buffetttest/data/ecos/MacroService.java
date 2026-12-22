package com.buffetttest.data.ecos;

import static com.buffetttest.data.JsonDoc.obj;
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

import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 스냅샷 선택 절 macroIndicators(E18). ECOS 응답은 ecos_raw에 남기고, 가용 시각은 받은 시각이 아니라
 * 그 관측이 공개된 시각(SOURCE_RECORD)이다. 마감까지 공개된 값만 고르므로 마감 뒤에 받아도 결과가 같다(결정 기록 53절).
 */
@Service
public class MacroService {

	private static final ZoneOffset KST = ZoneOffset.ofHours(9);
	static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

	private final JdbcClient jdbc;
	private final RestClient http;
	private final JsonMapper json;
	private final String key;
	private final String url;

	MacroService(JdbcClient jdbc, JsonMapper json, @Value("${ecos.url}") String url, @Value("${ecos.key}") String key) {
		this.jdbc = jdbc;
		this.json = json;
		this.http = RestClient.create();
		this.url = url;
		this.key = key;
	}

	record Raw(String request, JsonNode body, OffsetDateTime fetchedAt) {}

	/** asOf 예: 2026-12-19T09:00:00+09:00 */
	public Map<String, Object> macro(OffsetDateTime asOf) throws InterruptedException {
		LocalDate day = asOf.atZoneSameInstant(KST).toLocalDate();
		Map<String, List<Map<String, String>>> got = new LinkedHashMap<>();
		List<Map<String, Object>> sources = new ArrayList<>();
		for (Macro.Series s : Macro.SERIES) {
			Raw raw = fetch(s, day);
			got.put(s.key(), rows(raw));
			List<Map<String, String>> released = Macro.released(s, got.get(s.key()), day);
			if (released.isEmpty()) {
				continue;
			}
			String hash = sha256(raw.body().toString()).substring(0, 16);
			sources.add(obj("sourceId", "S" + (sources.size() + 1), "kind", "ECOS", "versionId", "ecos-" + s.stat() + "-" + hash,
					"series", s.name(), "availability", obj("availableBy", Macro.availableBy(s, released.getLast().get("TIME")),
							"method", "SOURCE_RECORD", "recordRef", "records/ecos/" + raw.request())));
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
	Raw fetch(Macro.Series s, LocalDate day) throws InterruptedException {
		return fetch(s, day, switch (s.cycle()) {
			case "D" -> day.minusDays(30);
			case "M" -> day.minusMonths(15);
			default -> day.minusYears(2);
		});
	}

	/** 공개 영역 시장 흐름(웹 화면 설계 5-3). 오늘(KST) 전 1년, 물가 상승률 계산에 1년을 더 받는다 */
	// 첫 방문자가 ECOS 응답(약 20초)을 기다리지 않게 매일 아침 그날 요청을 미리 받아 둔다
	@Scheduled(cron = "0 0 6 * * *", zone = "Asia/Seoul")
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

	/** 응답을 보관하는 이름. 월·분기는 구간 글자가 한 달·한 해 동안 같아 기준일을 붙여야 새로 공개된 값을 받는다 */
	static String request(Macro.Series s, LocalDate day, LocalDate start) {
		DateTimeFormatter f = switch (s.cycle()) {
			case "D" -> DateTimeFormatter.BASIC_ISO_DATE;
			case "M" -> DateTimeFormatter.ofPattern("yyyyMM");
			default -> null;
		};
		String from = f == null ? start.getYear() + "Q1" : start.format(f);
		String to = f == null ? day.getYear() + "Q4" : day.format(f);
		String path = String.join("/", s.stat(), s.cycle(), from, to, s.item());
		return s.cycle().equals("D") ? path : path + "?asOf=" + day;
	}

	private Raw fetch(Macro.Series s, LocalDate day, LocalDate start) throws InterruptedException {
		String request = request(s, day, start);
		Raw saved = jdbc.sql("SELECT body::text, fetched_at FROM ecos_raw WHERE request = ?").param(request)
				.query((rs, i) -> new Raw(request, json.readTree(rs.getString(1)), rs.getObject(2, OffsetDateTime.class))).optional().orElse(null);
		if (saved != null) {
			return saved;
		}
		String body = get(request);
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

	String get(String request) {
		try {
			String path = request.split("\\?")[0]; // 기준일은 보관용이라 주소에는 넣지 않는다
			return http.get().uri(java.net.URI.create(url + "/StatisticSearch/" + key + "/json/kr/1/1000/" + path)).retrieve().body(String.class);
		} catch (ResourceAccessException ex) {
			// 원래 메시지에는 주소가 들어 있고 주소 경로에 인증키가 있다. 로그에 남지 않게 요청만 적는다
			throw new ResponseStatusException(BAD_GATEWAY, "ECOS 연결 실패 " + request);
		}
	}

	private static String sha256(String s) {
		try {
			return String.format("%064x", new BigInteger(1, MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
