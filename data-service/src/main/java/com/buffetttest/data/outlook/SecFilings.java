package com.buffetttest.data.outlook;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 미국 SEC 8-K 공시와 첨부 보도자료. 연락처를 담은 User-Agent가 없으면 건너뛴다 */
final class SecFilings implements OutlookSource {

	private static final Logger log = LoggerFactory.getLogger(SecFilings.class);
	private static final Map<String, String> ITEMS = Map.of("2.02", "실적 발표", "7.01", "공정 공시", "8.01", "기타 주요 사항");
	// ponytail: 파일 이름으로 고르는 근사(index.json에 문서 종류가 없다). ex99·press·pr 이름이 아니면 고르지 않는다
	private static final Pattern RELEASE = Pattern.compile("(?i).*(ex-?_?99\\d*|press|pr\\d*)\\.htm");

	private final JsonMapper json;
	private final OutlookArchive archive;
	private final String userAgent;

	SecFilings(JsonMapper json, OutlookArchive archive, String userAgent) {
		this.json = json;
		this.archive = archive;
		this.userAgent = userAgent;
	}

	@Override
	public List<OutlookQuery> queries(Sector sector, Window w) {
		if (userAgent.isBlank()) {
			return List.of();
		}
		return sector.ciks().stream().map(cik -> new OutlookQuery("SEC_FILING",
				call("https://data.sec.gov/submissions/CIK" + "0".repeat(10 - cik.length()) + cik + ".json?asOf=" + w.to()),
				body -> withExhibits(filings(json.readTree(body), cik, w)))).toList();
	}

	private OutlookCall call(String request) {
		return OutlookCall.of(request).header("User-Agent", userAgent);
	}

	/** 8-K마다 첨부 보도자료(EX-99) 앞부분을 summary로 */
	private List<Map<String, Object>> withExhibits(List<Map<String, Object>> filings) {
		for (Map<String, Object> f : filings) {
			String folder = (String) f.remove("folder");
			String primary = ((String) f.get("url")).substring(folder.length());
			try {
				String name = exhibit(json.readTree(archive.fetch(call(folder + "index.json")).body()), primary);
				if (name != null) {
					f.put("summary", Markup.text(archive.fetch(call(folder + name)).body(), OutlookItems.EXCERPT));
					f.put("url", folder + name);
				}
			} catch (RuntimeException ex) {
				log.warn("SEC 첨부 {} 실패: {}", folder, ex.getMessage());
			}
		}
		return filings;
	}

	/** 8-K 가운데 실적 발표(2.02)·공정 공시(7.01)·기타 주요 사항(8.01). summary는 첨부 보도자료 발췌로 나중에 채운다 */
	static List<Map<String, Object>> filings(JsonNode body, String cik, Window w) {
		String name = body.path("name").asString("");
		JsonNode r = body.path("filings").path("recent");
		List<Map<String, Object>> out = new ArrayList<>();
		for (int i = 0; i < r.path("form").size(); i++) {
			if (!r.path("form").get(i).asString("").equals("8-K")) {
				continue;
			}
			List<String> kinds = new ArrayList<>();
			for (String code : r.path("items").get(i).asString("").split(",")) {
				if (ITEMS.containsKey(code.trim())) {
					kinds.add(ITEMS.get(code.trim()) + "(" + code.trim() + ")");
				}
			}
			String at = OffsetDateTime.parse(r.path("acceptanceDateTime").get(i).asString("")).atZoneSameInstant(Window.KST).format(Window.SECONDS);
			if (kinds.isEmpty() || !w.has(at)) {
				continue;
			}
			String folder = "https://www.sec.gov/Archives/edgar/data/" + cik + "/" + r.path("accessionNumber").get(i).asString("").replace("-", "") + "/";
			Map<String, Object> it = OutlookItems.item("SEC_FILING", name + " 8-K: " + String.join(", ", kinds), null, at,
					folder + r.path("primaryDocument").get(i).asString(""));
			it.put("folder", folder);
			out.add(it);
		}
		return out;
	}

	/** 공시 폴더의 index.json에서 첨부 보도자료(EX-99) 파일 이름. 본문·R 페이지·색인은 제외 */
	static String exhibit(JsonNode index, String primary) {
		for (JsonNode f : index.path("directory").path("item")) {
			String name = f.path("name").asString("");
			if (!name.equals(primary) && !name.matches("(?i)R\\d+\\.htm|.*index.*") && RELEASE.matcher(name).matches()) {
				return name;
			}
		}
		return null;
	}
}
