package com.buffetttest.data.outlook;

import static com.buffetttest.data.outlook.SectorOutlook.KST;
import static com.buffetttest.data.outlook.SectorOutlook.SECONDS;

import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import tools.jackson.databind.json.JsonMapper;

/**
 * 스냅샷 선택 절 sectorOutlook(E19). 내부 전용(Gateway 미노출). 응답 원본은 outlook_raw에 남기고 받은 시각을
 * 가용 확인 시각(ARCHIVED_RESPONSE)으로 쓴다. 출처 하나가 실패해도 나머지로 만든다(결정 기록 38절)
 */
@RestController
public class SectorOutlookController {

	private static final Logger log = LoggerFactory.getLogger(SectorOutlookController.class);
	private static final String DOD_RSS = "https://www.war.gov/DesktopModules/ArticleCS/RSS.ashx?ContentType=1&Site=945&max=50"; // defense.gov에서 옮김

	private final JdbcClient jdbc;
	private final JsonMapper json;
	private final RestClient http = RestClient.create();
	private final String secAgent;
	private final String eiaKey;
	private final String ecosUrl;
	private final String ecosKey;
	private final String dataKey;

	SectorOutlookController(JdbcClient jdbc, JsonMapper json, @Value("${sec.user-agent:}") String secAgent, @Value("${eia.key:}") String eiaKey,
			@Value("${ecos.url}") String ecosUrl, @Value("${ecos.key:}") String ecosKey, @Value("${data-go-kr.key:}") String dataKey) {
		this.dataKey = dataKey;
		this.jdbc = jdbc;
		this.json = json;
		this.secAgent = secAgent;
		this.eiaKey = eiaKey;
		this.ecosUrl = ecosUrl;
		this.ecosKey = ecosKey;
	}

	record Raw(String request, String body, OffsetDateTime fetchedAt) {}

	/** asOf 예: 2026-12-19T09:00:00+09:00. sector는 32절 섹터(없으면 공통 항목만) */
	@GetMapping("/v1/sector-outlook")
	public Map<String, Object> outlook(@RequestParam(required = false) String sector, @RequestParam OffsetDateTime asOf) {
		SectorOutlook.Window w = new SectorOutlook.Window(asOf);
		SectorOutlook.Topic t = SectorOutlook.topic(sector);
		List<Map<String, Object>> sources = new ArrayList<>();
		List<Map<String, Object>> items = new ArrayList<>();
		// 검색어(섹터 전용) → 제목·초록에 있는 것만. 기관·대통령 문서(공통)는 그대로
		Map<String, String> queries = new LinkedHashMap<>();
		t.registerTerms().forEach(term -> queries.put("&conditions%5Bterm%5D=" + enc(term), term));
		queries.put(SectorOutlook.COMMON_AGENCIES.stream().map(a -> "&conditions%5Bagencies%5D%5B%5D=" + a).reduce("", String::concat), null);
		queries.put("&conditions%5Btype%5D%5B%5D=PRESDOCU", null);
		queries.forEach((q, term) -> collect(sources, items, "US_FEDERAL_REGISTER",
				"https://www.federalregister.gov/api/v1/documents.json?per_page=50&order=newest" + q + "&conditions%5Bpublication_date%5D%5Bgte%5D="
						+ w.from() + "&conditions%5Bpublication_date%5D%5Blte%5D=" + w.to(), Map.of(),
				raw -> SectorOutlook.register(json.readTree(raw.body()), w, term)));
		collect(sources, items, "US_DOD_NEWS", DOD_RSS + "&asOf=" + w.to(), Map.of("User-Agent", "Mozilla/5.0"),
				raw -> SectorOutlook.rss(raw.body(), SectorOutlook.GEO, w));
		if (!secAgent.isBlank()) {
			for (String cik : t.ciks()) {
				collect(sources, items, "SEC_FILING", "https://data.sec.gov/submissions/CIK" + "0".repeat(10 - cik.length()) + cik + ".json?asOf=" + w.to(),
						Map.of("User-Agent", secAgent), raw -> withExhibits(SectorOutlook.filings(json.readTree(raw.body()), cik, w)));
			}
		}
		if (!eiaKey.isBlank()) {
			collect(sources, items, "EIA_PRICE", "https://api.eia.gov/v2/petroleum/pri/spt/data/?frequency=weekly&data%5B0%5D=value"
					+ "&facets%5Bseries%5D%5B%5D=RWTC&facets%5Bseries%5D%5B%5D=RBRTE&sort%5B0%5D%5Bcolumn%5D=period&sort%5B0%5D%5Bdirection%5D=desc"
					+ "&length=10&end=" + w.to(), Map.of(), raw -> SectorOutlook.oil(json.readTree(raw.body()), w));
		}

		String industry = SectorOutlook.bsiIndustry(sector);
		if (industry != null && !ecosKey.isBlank()) {
			// 요청 기록에는 키 자리에 ECOS_KEY를 남기고, 실제 호출 때만 키를 넣는다
			String month = w.to().substring(0, 7).replace("-", ""), start = LocalDate.parse(w.to()).minusMonths(4).toString().substring(0, 7).replace("-", "");
			collect(sources, items, "ECOS_BSI", ecosUrl + "/StatisticSearch/ECOS_KEY/json/kr/1/100/512Y007/M/" + start + "/" + month + "/AA/" + industry,
					Map.of(), raw -> SectorOutlook.bsi(json.readTree(raw.body()), w, false));
			collect(sources, items, "ECOS_BSI", ecosUrl + "/StatisticSearch/ECOS_KEY/json/kr/1/100/512Y008/M/" + start + "/" + month + "/BA/" + industry,
					Map.of(), raw -> SectorOutlook.bsi(json.readTree(raw.body()), w, true));
		}

		if (!dataKey.isBlank()) {
			korea(sector, w, sources, items);
		}

		List<Map<String, Object>> list = SectorOutlook.merge(items); // 같은 문서가 여러 검색어에 걸리면 하나만

		Map<String, Object> fieldSources = new LinkedHashMap<>();
		LinkedHashSet<String> used = new LinkedHashSet<>();
		for (int i = 0; i < list.size(); i++) {
			String id = (String) list.get(i).remove("sourceId");
			fieldSources.put("/sections/sectorOutlook/items/" + i, List.of(id));
			used.add(id);
		}
		Map<String, Object> section = obj("evidenceId", "E19", "sourceIds", new ArrayList<>(used), "presence", list.isEmpty() ? "NOT_FOUND" : "PRESENT",
				"sector", sector, "period", obj("from", w.from(), "to", w.to()), "items", list);
		return obj("asOf", asOf.withOffsetSameInstant(KST).format(SECONDS), "sources",
				sources.stream().filter(s -> used.contains(s.get("sourceId"))).toList(), "fieldSources", fieldSources,
				"sections", Map.of("sectorOutlook", section));
	}

	/** 공공데이터포털: 정책브리핑 정책뉴스, 관세청 10일 단위 수출·품목별 월간 수출(결정 기록 39절). 요청 기록에는 키 자리에 DATA_GO_KR_KEY를 남긴다 */
	private void korea(String sector, SectorOutlook.Window w, List<Map<String, Object>> sources, List<Map<String, Object>> items) {
		List<String> keywords = SectorOutlook.newsKeywords(sector);
		for (List<String> c : SectorOutlook.newsChunks(w)) {
			collect(sources, items, "KR_POLICY_NEWS", "https://apis.data.go.kr/1371000/policyNewsService2/policyNewsList2?serviceKey=DATA_GO_KR_KEY&startDate="
					+ c.get(0) + "&endDate=" + c.get(1), Map.of(), raw -> SectorOutlook.policyNews(raw.body(), keywords, w));
		}
		List<String> tenDay = SectorOutlook.tenDayFields(sector);
		if (!tenDay.isEmpty()) {
			LocalDate to = LocalDate.parse(w.to());
			String end = to.toString().substring(0, 7).replace("-", ""), start = to.minusYears(1).toString().substring(0, 7).replace("-", "");
			collect(sources, items, "KR_CUSTOMS_EXPORT", "https://apis.data.go.kr/1220000/prlstMmUtPrviExpAcrs/getPrlstMmUtPrviExpAcrs?serviceKey=DATA_GO_KR_KEY"
					+ "&strtYymm=" + start + "&endYymm=" + end + "&asOf=" + w.to(), Map.of(), raw -> SectorOutlook.tenDayExports(raw.body(), tenDay, w));
		}
		String month = SectorOutlook.hsMonth(w);
		String lastYear = String.valueOf(Integer.parseInt(month) - 100);
		for (Map.Entry<String, String> hs : SectorOutlook.hsCodes(sector)) {
			String base = "https://apis.data.go.kr/1220000/Itemtrade/getItemtradeList?serviceKey=DATA_GO_KR_KEY&hsSgn=" + hs.getKey();
			// 조회 기간이 1년 이내라 그 달과 전년 같은 달을 따로 받는다. 전년 응답은 출처에 넣지 않고 비교에만 쓴다
			collect(sources, items, "KR_CUSTOMS_EXPORT", base + "&strtYymm=" + month + "&endYymm=" + month, Map.of(),
					raw -> SectorOutlook.hsExport(raw.body(), fetch(base + "&strtYymm=" + lastYear + "&endYymm=" + lastYear, Map.of()).body(),
							hs.getValue(), hs.getKey(), month));
		}
	}

	/** 토요일 09:00 마감 전에 받아 두어 가용 확인 시각이 asOf 앞에 오게 한다 */
	@Scheduled(cron = "0 30 8 * * SAT", zone = "Asia/Seoul")
	void warm() {
		OffsetDateTime asOf = OffsetDateTime.of(LocalDate.now(KST), LocalTime.of(9, 0), KST);
		outlook(null, asOf);
		SectorOutlook.sectors().forEach(s -> outlook(s, asOf));
	}

	private void collect(List<Map<String, Object>> sources, List<Map<String, Object>> items, String kind, String request,
			Map<String, String> headers, Function<Raw, List<Map<String, Object>>> parse) {
		try {
			Raw raw = fetch(request, headers);
			List<Map<String, Object>> got = parse.apply(raw);
			if (got.isEmpty()) {
				return;
			}
			String id = "S" + (sources.size() + 1);
			sources.add(obj("sourceId", id, "kind", kind, "versionId", kind.toLowerCase() + "-" + sha256(raw.body()).substring(0, 16),
					"url", request.replaceAll("[?&]asOf=[^&]*", ""), "availability", obj("availableBy", raw.fetchedAt().atZoneSameInstant(KST).format(SECONDS),
							"method", "ARCHIVED_RESPONSE", "recordRef", "records/outlook/" + sha256(request).substring(0, 16))));
			got.forEach(it -> it.put("sourceId", id));
			items.addAll(got);
		} catch (RuntimeException ex) {
			// 선택 절이라 출처 하나가 실패해도 나머지로 만든다
			log.warn("업종 동향 {} 실패: {}", kind, ex.getMessage());
		}
	}

	/** 8-K마다 첨부 보도자료(EX-99) 앞부분을 summary로 */
	private List<Map<String, Object>> withExhibits(List<Map<String, Object>> filings) {
		for (Map<String, Object> f : filings) {
			String folder = (String) f.remove("folder");
			String primary = ((String) f.get("url")).substring(folder.length());
			try {
				String name = SectorOutlook.exhibit(json.readTree(fetch(folder + "index.json", Map.of("User-Agent", secAgent)).body()), primary);
				if (name != null) {
					f.put("summary", SectorOutlook.text(fetch(folder + name, Map.of("User-Agent", secAgent)).body(), SectorOutlook.EXCERPT));
					f.put("url", folder + name);
				}
			} catch (RuntimeException ex) {
				log.warn("SEC 첨부 {} 실패: {}", folder, ex.getMessage());
			}
		}
		return filings;
	}

	/** 같은 요청은 다시 부르지 않는다. EIA·ECOS·공공데이터포털 키는 요청 기록에 남기지 않는다 */
	private Raw fetch(String request, Map<String, String> headers) {
		Raw saved = jdbc.sql("SELECT body, fetched_at FROM outlook_raw WHERE request = ?").param(request)
				.query((rs, i) -> new Raw(request, rs.getString(1), rs.getObject(2, OffsetDateTime.class))).optional().orElse(null);
		if (saved != null) {
			return saved;
		}
		// asOf는 날짜 조건이 없는 피드(국방부·SEC)를 주마다 따로 보관하려고 요청 기록에만 붙인다
		String url = request.replaceAll("[?&]asOf=[^&]*", "");
		url = request.contains("api.eia.gov") ? url + "&api_key=" + eiaKey
				: url.replace("/ECOS_KEY/", "/" + ecosKey + "/").replace("serviceKey=DATA_GO_KR_KEY", "serviceKey=" + enc(dataKey));
		String body = http.get().uri(URI.create(url)).headers(h -> headers.forEach(h::set)).retrieve().body(String.class);
		if (request.contains("/ECOS_KEY/")) {
			SectorOutlook.bsi(json.readTree(body), new SectorOutlook.Window(OffsetDateTime.now(KST)), false); // ECOS 오류(키 등)는 200으로 와서 보관 전에 거른다
		}
		if (request.contains("DATA_GO_KR_KEY") && !body.matches("(?s).*<resultCode>0+</resultCode>.*")) {
			// 공공데이터포털 오류(키·조회 기간 등)도 200으로 온다. 보관하면 다시 부르지 않으므로 거른다
			throw new IllegalStateException("공공데이터포털 " + body.replaceAll("(?s).*<resultMsg>([^<]*)</resultMsg>.*", "$1"));
		}
		try {
			Thread.sleep(150); // 연속 호출 간격(SEC는 초당 10회 이하)
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return jdbc.sql("INSERT INTO outlook_raw (request, body) VALUES (?, ?) ON CONFLICT (request) DO UPDATE SET request = EXCLUDED.request RETURNING body, fetched_at")
				.params(request, body).query((rs, i) -> new Raw(request, rs.getString(1), rs.getObject(2, OffsetDateTime.class))).single();
	}

	private static String enc(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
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
