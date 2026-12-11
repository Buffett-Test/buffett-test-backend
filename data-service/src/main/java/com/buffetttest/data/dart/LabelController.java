package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.Elements.obj;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.json.JsonMapper;

// A06-01: 워커(CompanyLabeler API 초안)로 종목 라벨을 받아 검수 대기로 저장하고, 관리자가 승인한다(결정 기록 25절)
@RestController
public class LabelController {

	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final DartClient dart;
	private final ElementsController elements;
	private final RestClient worker;

	LabelController(JdbcClient jdbc, JsonMapper json, DartClient dart, ElementsController elements, @Value("${processor.url}") String url) {
		this.jdbc = jdbc;
		this.json = json;
		this.dart = dart;
		this.elements = elements;
		var factory = new SimpleClientHttpRequestFactory();
		factory.setReadTimeout(Duration.ofSeconds(120));
		this.worker = RestClient.builder().baseUrl(url).requestFactory(factory).build();
	}

	/** stockCode가 없으면 현재 구성종목 전체를 차례로. baseDate(YYYYMMDD)까지 수집한 정기보고서로 라벨링한다 */
	@PostMapping("/admin/labels/run")
	Map<String, Object> run(@RequestParam(required = false) String stockCode, @RequestParam String baseDate) {
		List<String> targets = stockCode != null ? List.of(stockCode)
				: jdbc.sql("SELECT stock_code FROM constituent WHERE end_date IS NULL ORDER BY market, stock_code").query(String.class).list();
		List<Map<String, Object>> labeled = new ArrayList<>(), failed = new ArrayList<>();
		for (String code : targets) {
			try {
				labeled.add(label(code, baseDate));
			} catch (ResponseStatusException e) {
				failed.add(obj("stockCode", code, "reason", e.getReason()));
			} catch (RestClientException e) {
				failed.add(obj("stockCode", code, "reason", "워커 호출 실패: " + e.getMessage()));
			}
		}
		return obj("baseDate", baseDate, "labeled", labeled, "failed", failed);
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> label(String stockCode, String baseDate) {
		var company = jdbc.sql("SELECT corp_code, corp_name FROM dart_corp WHERE stock_code = ?").param(stockCode)
				.query((rs, i) -> Map.of("corpCode", rs.getString(1), "name", rs.getString(2))).optional()
				.orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "고유번호 없음: " + stockCode));
		String corp = company.get("corpCode");
		Map<String, Object> e = elements.elements(stockCode, baseDate);

		// 요소 ②·④ 중 원문이 있는 발췌만 보낸다. 확인용으로 evidenceId별 원문을 모아 둔다
		List<Map<String, Object>> evidence = new ArrayList<>();
		Map<String, String> texts = new LinkedHashMap<>();
		List<String> sourceIds = new ArrayList<>();
		for (Map<String, Object> x : (List<Map<String, Object>>) e.get("excerpts")) {
			if (List.of("E02", "E04").contains(x.get("evidenceId")) && "PRESENT".equals(x.get("presence"))) {
				String text = String.join("\n", (List<String>) x.get("lines"));
				String sourceId = ((List<String>) x.get("sourceIds")).getFirst();
				evidence.add(obj("evidenceId", x.get("evidenceId"), "field", x.get("field"), "sourceId", sourceId, "text", text));
				texts.merge((String) x.get("evidenceId"), text, (a, b) -> a + "\n" + b);
				sourceIds.add(sourceId);
			}
		}
		if (evidence.isEmpty()) {
			throw new ResponseStatusException(NOT_FOUND, "요소 ②·④ 원문 없음: " + stockCode);
		}
		Map<String, Object> industry = Industry.of(dart, corp);
		Map<String, Object> request = obj("requestId", "LB-" + corp + "-" + baseDate,
				"company", obj("corpCode", corp, "stockCode", stockCode, "name", company.get("name"), "industryCode", industry.get("industryCode")),
				"labelSet", Labels.SET, "evidence", evidence);
		Map<String, Object> res = worker.post().uri("/v1/company-labels").contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(request).retrieve().body(Map.class);

		Map<String, Object> picked = Labels.select((List<Map<String, Object>>) res.get("segments"), texts);
		List<Map<String, Object>> labels = (List<Map<String, Object>>) picked.get("labels");
		String type = Labels.companyType((String) industry.get("companyType"), labels);
		Map<String, Object> run = (Map<String, Object>) res.getOrDefault("run", Map.of());
		List<String> rceptNos = ((List<Map<String, Object>>) e.get("sources")).stream()
				.filter(s -> sourceIds.contains(s.get("sourceId"))).map(s -> (String) s.get("rceptNo")).toList();
		jdbc.sql("""
				INSERT INTO company_label (corp_code, as_of, industry_code, labels, evidence, company_type, rationale, issues, source_ids, model, prompt_version)
				VALUES (?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?::jsonb, ?::jsonb, ?, ?)
				ON CONFLICT (corp_code, as_of) DO UPDATE SET industry_code = EXCLUDED.industry_code, labels = EXCLUDED.labels, evidence = EXCLUDED.evidence, company_type = EXCLUDED.company_type,
				  rationale = EXCLUDED.rationale, issues = EXCLUDED.issues, source_ids = EXCLUDED.source_ids, model = EXCLUDED.model,
				  prompt_version = EXCLUDED.prompt_version, status = 'PENDING_REVIEW', created_at = now(), reviewed_at = NULL""")
				.params(corp, LocalDate.parse(baseDate, YMD), industry.get("industryCode"), json.writeValueAsString(labels),
						json.writeValueAsString(picked.get("evidence")), type, res.get("rationale"),
						json.writeValueAsString(picked.get("issues")), json.writeValueAsString(rceptNos), run.get("model"), run.get("promptVersion"))
				.update();
		return obj("stockCode", stockCode, "name", company.get("name"), "labels", labels, "companyType", type, "issues", picked.get("issues"));
	}

	/** 검수 목록 */
	@GetMapping("/admin/labels")
	List<Map<String, Object>> list(@RequestParam(defaultValue = "PENDING_REVIEW") String status) {
		return jdbc.sql("""
				SELECT l.corp_code, c.stock_code, c.corp_name, l.as_of, l.labels::text, l.company_type, l.rationale, l.issues::text
				FROM company_label l JOIN dart_corp c USING (corp_code) WHERE l.status = ? ORDER BY c.stock_code""")
				.param(status)
				.query((rs, i) -> obj("corpCode", rs.getString(1), "stockCode", rs.getString(2), "name", rs.getString(3),
						"asOf", rs.getDate(4).toLocalDate().toString(), "labels", json.readValue(rs.getString(5), List.class),
						"companyType", rs.getString(6), "rationale", rs.getString(7), "issues", json.readValue(rs.getString(8), List.class)))
				.list();
	}

	/** 승인. labels를 주면 그걸로 고쳐 승인한다(라벨은 표준 목록 안에서만, 기업 유형은 다시 계산) */
	@SuppressWarnings("unchecked")
	@PostMapping("/admin/labels/approve")
	Map<String, Object> approve(@RequestBody Map<String, Object> body) {
		String corp = (String) body.get("corpCode");
		LocalDate asOf = LocalDate.parse((String) body.get("asOf"));
		List<Map<String, Object>> labels = (List<Map<String, Object>>) body.get("labels");
		String type = null;
		if (labels != null) {
			labels.stream().map(l -> (String) l.get("label")).filter(l -> !Labels.SET.contains(l)).findFirst().ifPresent(l -> {
				throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "표준 목록에 없는 라벨: " + l);
			});
			type = Labels.companyType((String) Industry.of(dart, corp).get("companyType"), labels);
		}
		int n = jdbc.sql("""
				UPDATE company_label SET status = 'APPROVED', reviewed_at = now(),
				  labels = COALESCE(?::jsonb, labels), company_type = COALESCE(?, company_type)
				WHERE corp_code = ? AND as_of = ?""")
				.params(labels == null ? null : json.writeValueAsString(labels), type, corp, asOf).update();
		if (n == 0) {
			throw new ResponseStatusException(NOT_FOUND, "라벨 없음: " + corp + " " + asOf);
		}
		return obj("corpCode", corp, "asOf", asOf.toString(), "status", "APPROVED");
	}

	/** 사전 선별용: 승인된 최신 라벨. 없으면 null */
	Map<String, Object> approved(String corp) {
		return jdbc.sql("SELECT labels::text, company_type FROM company_label WHERE corp_code = ? AND status = 'APPROVED' ORDER BY as_of DESC LIMIT 1")
				.param(corp)
				.query((rs, i) -> obj("segmentLabels", json.readValue(rs.getString(1), List.class), "companyType", rs.getString(2)))
				.optional().orElse(null);
	}
}
