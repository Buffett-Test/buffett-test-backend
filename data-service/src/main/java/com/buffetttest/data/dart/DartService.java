package com.buffetttest.data.dart;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipInputStream;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;


import static com.buffetttest.data.dart.DartClient.rows;

import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT;
import com.buffetttest.data.dart.Reports.Period;
import com.buffetttest.data.dart.Reports.Report;

// A01-02: 정기보고서·재무 원본 수집. 값 추출(15개 요소)은 A01-03에서 dart_raw·dart_document를 읽어 만든다.
// ponytail: /admin 인증 없음 (A07 전까지 로컬 전용)
@Service
public class DartService {

	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

	private final JdbcClient jdbc;
	private final DartClient dart;

	DartService(JdbcClient jdbc, DartClient dart) {
		this.jdbc = jdbc;
		this.dart = dart;
	}

	/** corpCode.xml로 상장사 고유번호를 다시 넣는다 */
	@Transactional
	Map<String, Object> refreshCorpCodes() throws IOException, XMLStreamException {
		byte[] zip = dart.zip("corpCode.xml", Map.of());
		int n = 0;
		try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
			in.getNextEntry();
			XMLStreamReader x = XMLInputFactory.newDefaultFactory().createXMLStreamReader(in, "UTF-8");
			Map<String, String> row = new LinkedHashMap<>();
			String tag = null;
			while (x.hasNext()) {
				switch (x.next()) {
					case XMLStreamReader.START_ELEMENT -> tag = x.getLocalName();
					case XMLStreamReader.CHARACTERS -> {
						if (tag != null) {
							row.merge(tag, x.getText(), String::concat);
						}
					}
					case XMLStreamReader.END_ELEMENT -> {
						if (x.getLocalName().equals("list")) {
							String stock = row.getOrDefault("stock_code", "").strip();
							if (!stock.isEmpty()) {
								jdbc.sql("""
										INSERT INTO dart_corp VALUES (?, ?, ?, ?)
										ON CONFLICT (corp_code) DO UPDATE SET stock_code = EXCLUDED.stock_code,
										    corp_name = EXCLUDED.corp_name, modify_date = EXCLUDED.modify_date""")
										.params(row.get("corp_code").strip(), stock, row.get("corp_name").strip(),
												row.getOrDefault("modify_date", "").strip())
										.update();
								n++;
							}
							row.clear();
						}
						tag = null;
					}
					default -> { }
				}
			}
		}
		return Map.of("listed", n);
	}

	/**
	 * 한 기업의 기준일(YYYYMMDD) 평가에 필요한 OpenDART 원본을 모은다. 이미 받은 응답은 다시 부르지 않는다.
	 * 받는 것: 재무제표 전체(최신·사업보고서·직전 분기), ③⑨⑫⑮ 구조화 API, 원문(최신·사업·반기·직전 기간).
	 */
	@Transactional
	public Map<String, Object> collect(String stockCode, String baseDate) {
		String corp = jdbc.sql("SELECT corp_code FROM dart_corp WHERE stock_code = ?").param(stockCode)
				.query(String.class).optional()
				.orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "고유번호 없음. /admin/dart/corp-codes/refresh 먼저: " + stockCode));
		int before = dart.fetched;

		TreeMap<Period, Report> got = listReports(corp, stockCode, baseDate);
		Reports.Picked p = Reports.pick(got);
		if (p == null) {
			throw new ResponseStatusException(UNPROCESSABLE_CONTENT, "기준일까지 제출된 사업보고서 없음: " + stockCode);
		}
		got.forEach((period, r) -> save(corp, period, r));
		String fs = fetchStatements(corp, got, p);
		fetchPeriodic(corp, p);
		Map<String, Object> reports = fetchDocuments(got, p);
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("corpCode", corp);
		out.putAll(Industry.of(dart, corp)); // 사전 선별에서 쓸 업종코드를 토요일에 미리 받아 둔다
		out.put("fsDiv", fs);
		out.put("reports", reports);
		out.put("dartCalls", dart.fetched - before);
		return out;
	}

	private TreeMap<Period, Report> listReports(String corp, String stockCode, String baseDate) {
		String begin = LocalDate.parse(baseDate, YMD).minusDays(460).format(YMD);
		JsonNode list = dart.get("list", Map.of("corp_code", corp, "bgn_de", begin, "end_de", baseDate,
				"pblntf_ty", "A", "page_count", "100"), false);
		try {
			return Reports.periods(rows(list), baseDate);
		} catch (IllegalArgumentException e) {
			throw new ResponseStatusException(UNPROCESSABLE_CONTENT, e.getMessage());
		}
	}

	/** 재무: 연결이 없으면 별도. 같은 기준을 모든 기간에 쓰고, 고른 기준을 보고서에 적는다 */
	private String fetchStatements(String corp, TreeMap<Period, Report> got, Reports.Picked p) {
		String fs = statements(corp, p.latest(), "CFS").isEmpty() ? "OFS" : "CFS";
		Set<Period> fin = new LinkedHashSet<>(List.of(p.latest(), p.annual()));
		if (p.latest().month() > 3 && p.latest().month() < 12) { // 분기 단독 현금흐름 = 누계 - 직전 분기 누계
			fin.add(new Period(p.latest().year(), p.latest().month() - 3));
		}
		for (Period f : fin) {
			statements(corp, f, fs);
		}
		jdbc.sql("UPDATE dart_report SET fs_div = ? WHERE rcept_no IN (?, ?)")
				.params(fs, got.get(p.latest()).rceptNo(), got.get(p.annual()).rceptNo()).update();
		return fs;
	}

	private void fetchPeriodic(String corp, Reports.Picked p) {
		for (String api : List.of("alotMatter", "irdsSttus", "cprndNrdmpBlce", "hyslrSttus", "hyslrChgSttus")) {
			periodic(api, corp, p.latest());
		}
		if (p.previous() != null) { // 최근 보고서 최대주주 표가 비었을 때 쓸 직전 보고서 (결정 기록 16절)
			periodic("hyslrSttus", corp, p.previous());
			periodic("hyslrChgSttus", corp, p.previous());
		}
		for (Period a : new LinkedHashSet<>(List.of(p.latest(), p.annual()))) {
			periodic("accnutAdtorNmNdAdtOpinion", corp, a);
		}
		if (p.holding() != null) {
			periodic("otrCprInvstmntSttus", corp, p.holding());
		}
	}

	/** 원문 발췌에 쓸 보고서 원문. 역할별 보고서를 응답에 적는다 */
	private Map<String, Object> fetchDocuments(TreeMap<Period, Report> got, Reports.Picked p) {
		Map<String, Period> docs = new LinkedHashMap<>();
		docs.put("latest", p.latest());
		docs.put("annual", p.annual());
		if (p.holding() != null) {
			docs.put("holding", p.holding());
		}
		if (p.previous() != null) {
			docs.put("previous", p.previous());
		}
		Map<String, Object> reports = new LinkedHashMap<>();
		docs.forEach((role, period) -> {
			Report r = got.get(period);
			dart.document(r.rceptNo());
			reports.put(role, Map.of("period", period.year() + "." + period.month(), "rceptNo", r.rceptNo(), "name", r.name()));
		});
		return reports;
	}

	/** 새 정기보고서(정정본 포함)를 넣는다. 같은 기간에 더 오래된 접수번호가 있으면 그 기간 캐시를 지워 다시 받게 한다 */
	private void save(String corp, Period period, Report r) {
		int inserted = jdbc.sql("""
				INSERT INTO dart_report (rcept_no, corp_code, bsns_year, month, report_nm, rcept_dt)
				VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""")
				.params(r.rceptNo(), corp, period.year(), period.month(), r.name(), r.rceptDt()).update();
		if (inserted > 0) {
			jdbc.sql("DELETE FROM dart_raw WHERE corp_code = ? AND bsns_year = ? AND reprt_code = ?")
					.params(corp, period.year(), period.reprtCode()).update();
		}
	}

	private List<Map<String, String>> statements(String corp, Period p, String fs) {
		return rows(dart.get("fnlttSinglAcntAll", Map.of("corp_code", corp, "bsns_year", "" + p.year(),
				"reprt_code", p.reprtCode(), "fs_div", fs), true));
	}

	private void periodic(String api, String corp, Period p) {
		dart.get(api, Map.of("corp_code", corp, "bsns_year", "" + p.year(), "reprt_code", p.reprtCode()), true);
	}
}
