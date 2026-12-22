package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.Elements.head;
import static com.buffetttest.data.dart.Elements.obj;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.server.ResponseStatusException;


import static com.buffetttest.data.dart.DartClient.rows;

import tools.jackson.databind.JsonNode;
import com.buffetttest.data.krx.Krx;
import com.buffetttest.data.dart.Reports.Period;
import com.buffetttest.data.dart.Reports.Report;

// A01-03: 수집해 둔 OpenDART 원본으로 ①③⑨⑫⑮ 절을 만든다. 스냅샷 조립·해시(A03)가 이 결과를 쓴다.
// 원본이 없으면 DartClient가 받아 저장한다. 정기보고서 목록은 /admin/dart/collect로 먼저 넣어야 한다.
@Service
public class ElementsService {

	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

	private final JdbcClient jdbc;
	private final DartClient dart;
	private final Krx krx;

	ElementsService(JdbcClient jdbc, DartClient dart, Krx krx) {
		this.jdbc = jdbc;
		this.dart = dart;
		this.krx = krx;
	}

	public Map<String, Object> elements(String stockCode, String baseDate) {
		return elements(stockCode, baseDate, true);
	}

	/** full이 false면 ①③⑨⑫만 만든다: ⑮(KRX 상장주식수)·원문 발췌를 건너뛴다 (공개 영역용) */
	public Map<String, Object> elements(String stockCode, String baseDate, boolean full) {
		// 절마다 쓰는 순서대로 만든다: issues와 fieldSources의 순서가 스냅샷 해시에 들어간다
		Assembly a = new Assembly(stockCode, baseDate);
		Map<String, Object> core = a.coreFinancials();
		Map<String, Object> returns = a.shareholderReturns();
		Map<String, Object> audit = a.audit();
		Map<String, Object> governance = a.governance();
		Map<String, Object> sections = obj("coreFinancials", core, "shareholderReturns", returns, "audit", audit, "governance", governance);
		if (!full) {
			return a.document(sections, null);
		}
		sections.put("listedHoldings", a.listedHoldings());
		return a.document(sections, a.excerpts());
	}

	/** 한 기업·기준일의 절을 만드는 동안 읽은 보고서, 출처 ID, 정정본 기록을 함께 들고 다닌다 */
	private final class Assembly {

		private final String stockCode;
		private final String baseDate;
		private final String corp;
		private final TreeMap<Period, Report> got;
		private final Reports.Picked p;
		private final String fs;
		private final Map<String, Object> basis;
		private final Period latest;
		private final boolean quarterly;
		private final Period prevQuarter;
		private final String since;
		// 출처: 실제로 읽은 정기보고서마다 하나
		private final Map<Period, String> ids = new LinkedHashMap<>();
		private final List<Map<String, Object>> sources = new ArrayList<>();
		private final Map<String, Object> fieldSources = new LinkedHashMap<>();
		// 마감 후 정정본은 핵심 근거에서 빼고 다음 배치에 반영한다 (스냅샷 스키마 2절)
		private final List<Map<String, Object>> issues = new ArrayList<>();

		Assembly(String stockCode, String baseDate) {
			this.stockCode = stockCode;
			this.baseDate = baseDate;
			CompanyReports reports = CompanyReports.load(jdbc, stockCode, baseDate);
			corp = reports.corp();
			got = reports.got();
			p = reports.picked();
			fs = reports.fs();
			basis = reports.basis();
			latest = p.latest();
			quarterly = latest.month() != 12;
			prevQuarter = quarterly && latest.month() > 3 ? new Period(latest.year(), latest.month() - 3) : null;
			for (Period used : new Period[] {latest, quarterly ? p.annual() : null, p.holding(), prevQuarter, p.previous()}) {
				if (used != null && got.containsKey(used) && !ids.containsKey(used)) {
					String id = "S" + (ids.size() + 1);
					ids.put(used, id);
					sources.add(source(id, used, got.get(used)));
				}
			}
			since = LocalDate.parse(baseDate, YMD).minusYears(3).format(YMD);
		}

		private List<Map<String, String>> use(JsonNode node, String label) {
			return Elements.beforeDeadline(rows(node), baseDate, label, issues);
		}

		private List<Map<String, String>> periodicRows(String api, Period period) {
			return use(periodic(api, corp, period), api + " " + period);
		}

		// 그 기간에 연결 재무가 없으면 별도로 대체(SEPARATE_FALLBACK)
		private List<Map<String, String>> fin(Period period) {
			String label = "fnlttSinglAcntAll " + period;
			return Elements.beforeDeadline(
					Elements.statementsOrSeparate(div -> rows(statements(corp, period, div)), fs, label, issues), baseDate, label, issues);
		}

		/** ① */
		Map<String, Object> coreFinancials() {
			String sLatest = ids.get(latest), sAnnual = ids.get(p.annual());
			List<Map<String, String>> latestStatements = fin(latest);
			List<Map<String, Object>> rows = Elements.coreRows(latest, latestStatements, fin(p.annual()),
					prevQuarter == null ? List.of() : fin(prevQuarter));
			List<String> coreIds = new ArrayList<>(List.of(sLatest));
			for (int i = 0; i < rows.size(); i++) {
				Map<String, Object> r = rows.get(i);
				boolean fromAnnual = "FY".equals(r.get("periodType")) && quarterly;
				boolean quarterCf = "QUARTER".equals(r.get("periodType")) && ids.containsKey(prevQuarter);
				fieldSources.put("/sections/coreFinancials/rows/" + i,
						fromAnnual ? List.of(sAnnual) : quarterCf ? List.of(sLatest, ids.get(prevQuarter)) : List.of(sLatest));
			}
			if (quarterly) {
				coreIds.add(sAnnual);
			}
			if (prevQuarter != null && ids.containsKey(prevQuarter)) {
				coreIds.add(ids.get(prevQuarter));
			}
			Map<String, Object> core = head("E01", coreIds, latestStatements.isEmpty() ? "NOT_FOUND" : "PRESENT");
			core.put("rows", rows);
			return core;
		}

		/** ③ 미상환 CB·BW는 원문 표(III-7) 파싱 뒤 채운다 (A01-04) */
		Map<String, Object> shareholderReturns() {
			List<Map<String, String>> dividendRows = periodicRows("alotMatter", latest);
			List<Map<String, String>> bondRows = periodicRows("cprndNrdmpBlce", latest);
			Map<String, Object> returns = head("E03", List.of(ids.get(latest)), "PRESENT");
			returns.put("dividends", Elements.dividends(latest, dividendRows));
			returns.put("capitalChanges", Elements.capitalChanges(periodicRows("irdsSttus", latest), since));
			returns.put("convertibles", null);
			returns.put("bondsOutstanding", Elements.bondsOutstanding(bondRows));
			fieldSources.put("/sections/shareholderReturns", List.of(ids.get(latest)));
			return returns;
		}

		/** ⑨ */
		Map<String, Object> audit() {
			String sAnnual = ids.get(p.annual());
			Map<String, Object> auditBody = Elements.audit(periodicRows("accnutAdtorNmNdAdtOpinion", p.annual()),
					periodicRows("accnutAdtorNmNdAdtOpinion", latest));
			Map<String, Object> audit = head("E09", List.of(sAnnual == null ? ids.get(latest) : sAnnual),
					auditBody == null ? "NOT_FOUND" : "PRESENT");
			if (auditBody != null) {
				audit.putAll(auditBody);
			}
			fieldSources.put("/sections/audit", audit.get("sourceIds"));
			return audit;
		}

		/**
		 * ⑫ 대주주 등과의 거래는 원문 X장 (A01-04).
		 * 최근 보고서 표가 비어 있으면(값이 모두 "-") 직전 보고서 값 (결정 기록 16절)
		 */
		Map<String, Object> governance() {
			Period holderAt = latest, changeAt = latest;
			List<Map<String, String>> holderRows = periodicRows("hyslrSttus", latest);
			if (Elements.blank(holderRows, "trmend_posesn_stock_qota_rt") && ids.containsKey(p.previous())) {
				holderAt = p.previous();
				holderRows = periodicRows("hyslrSttus", holderAt);
			}
			List<Map<String, String>> changeRows = periodicRows("hyslrChgSttus", latest);
			if (Elements.blank(changeRows, "qota_rt") && ids.containsKey(p.previous())) {
				changeAt = p.previous();
				changeRows = periodicRows("hyslrChgSttus", changeAt);
			}
			Map<String, Object> holder = Elements.largestHolder(holderRows);
			List<String> governanceIds = new ArrayList<>(new java.util.LinkedHashSet<>(List.of(ids.get(holderAt), ids.get(changeAt))));
			Map<String, Object> governance = head("E12", governanceIds, holder == null ? "NOT_FOUND" : "PRESENT");
			governance.put("largestHolder", holder);
			governance.put("changes", Elements.holderChanges(changeRows, since));
			governance.put("relatedTransactions", null);
			fieldSources.put("/sections/governance", governanceIds);
			return governance;
		}

		/** ⑮ 금융업은 API가 값을 주지 않을 수 있다 → NOT_FOUND (원문 XII 보충은 A01-04) */
		Map<String, Object> listedHoldings() {
			if (p.holding() == null) {
				return head("E15", List.of(ids.get(latest)), "NOT_FOUND");
			}
			List<Map<String, String>> stakeRows = periodicRows("otrCprInvstmntSttus", p.holding());
			List<Map<String, Object>> items = ElementsService.this.listedHoldings(stakeRows, p.holding());
			boolean empty = stakeRows.stream().allMatch(r -> Elements.num(r.get("trmend_blce_acntbk_amount")) == null);
			Map<String, Object> holdings = head("E15", List.of(ids.get(p.holding())), empty ? "NOT_FOUND" : items.isEmpty() ? "NONE" : "PRESENT");
			holdings.put("items", items);
			holdings.put("marketValueToMarketCap", null);
			fieldSources.put("/sections/listedHoldings", List.of(ids.get(p.holding())));
			return holdings;
		}

		/** ②④⑤⑥⑦⑧⑩⑪⑬⑭ 원문 발췌와 ③⑨⑫ 원문 보충. ReportSummarizer가 이걸로 요약·값을 만든다 */
		List<Map<String, Object>> excerpts() {
			Map<Period, ReportDocument> docs = new HashMap<>();
			java.util.function.Function<Period, Excerpts.Doc> doc = period -> period == null ? null : new Excerpts.Doc(
					docs.computeIfAbsent(period, k -> ReportDocument.fromZip(dart.document(got.get(k).rceptNo()), got.get(k).rceptNo())), ids.get(period));
			return Excerpts.build(doc.apply(latest), doc.apply(p.annual()), doc.apply(p.previous()), fs.equals("CFS"));
		}

		/** excerpts가 null이면(공개 영역용) 그 키를 넣지 않는다 */
		Map<String, Object> document(Map<String, Object> sections, List<Map<String, Object>> excerpts) {
			Map<String, Object> document = obj("companyId", stockCode, "baseDate", baseDate,
					"basis", basis, "sources", sources, "fieldSources", fieldSources, "sections", sections);
			if (excerpts != null) {
				document.put("excerpts", excerpts);
			}
			document.put("issues", issues);
			return document;
		}
	}

	public static Map<String, Object> source(String id, Period period, Report r) {
		String type = switch (period.month()) {
			case 3 -> "Q1";
			case 6 -> "H1";
			case 9 -> "Q3";
			default -> "FY";
		};
		String end = period.year() + "-" + (period.month() == 3 ? "03-31" : period.month() == 6 ? "06-30" : period.month() == 9 ? "09-30" : "12-31");
		LocalDate published = LocalDate.parse(r.rceptDt(), YMD);
		// 접수일은 날짜 단위라 다음 날 00:00에는 가용했다고 본다
		return obj("sourceId", id, "kind", "DART_REPORT", "versionId", r.rceptNo(), "reportType", type,
				"rceptNo", r.rceptNo(), "periodEnd", end, "publishedAt", published.toString(),
				"availability", obj("availableBy", published.plusDays(1) + "T00:00:00+09:00", "method", "SOURCE_RECORD",
						"recordRef", "records/dart/" + r.rceptNo()),
				"url", "https://dart.fss.or.kr/dsaf001/main.do?rcpNo=" + r.rceptNo());
	}

	/**
	 * 사전 선별의 지주 판정용(결정 기록 26절): ⑮ 상장 자회사 보유 목록만 만든다. 정기보고서를 수집하지 않았거나 보유 현황 보고서가 없으면 null
	 */
	public List<Map<String, Object>> listedHoldings(String corp, String baseDate) {
		List<Map<String, String>> saved = jdbc.sql("SELECT rcept_no, report_nm, rcept_dt FROM dart_report WHERE corp_code = ?").param(corp)
				.query((rs, i) -> Map.of("rcept_no", rs.getString(1), "report_nm", rs.getString(2), "rcept_dt", rs.getString(3))).list();
		Reports.Picked p = Reports.pick(Reports.periods(saved, baseDate));
		if (p == null || p.holding() == null) {
			return null;
		}
		List<Map<String, String>> rows = Elements.beforeDeadline(rows(periodic("otrCprInvstmntSttus", corp, p.holding())), baseDate,
				"otrCprInvstmntSttus " + p.holding(), new ArrayList<>());
		return listedHoldings(rows, p.holding());
	}

	private List<Map<String, Object>> listedHoldings(List<Map<String, String>> stakeRows, Period holding) {
		String holdingEnd = holding.year() + (holding.month() == 6 ? "0630" : "1231");
		ensurePrices(holdingEnd);
		return Elements.listedHoldings(stakeRows, listedCompanies(holdingEnd)::get);
	}

	/** 기준일 이전 KRX 상장주식수가 없으면 가까운 거래일을 받아 둔다 (최대 열흘 전까지) */
	private void ensurePrices(String date) {
		Integer stored = jdbc.sql("SELECT count(*) FROM krx_daily WHERE bas_dd <= ? AND bas_dd > ?")
				.params(date, LocalDate.parse(date, YMD).minusDays(10).format(YMD)).query(Integer.class).single();
		if (stored > 0) {
			return;
		}
		for (LocalDate d = LocalDate.parse(date, YMD); d.isAfter(LocalDate.parse(date, YMD).minusDays(10)); d = d.minusDays(1)) {
			try {
				for (String market : Krx.PATHS.keySet()) {
					krx.day(market, d.format(YMD));
				}
				return;
			} catch (ResponseStatusException holiday) {
				// 휴장일
			}
		}
	}

	/** 정규화한 법인명 → 종목코드·상장주식수 */
	private Map<String, Elements.Listed> listedCompanies(String date) {
		return Elements.index(jdbc.sql("""
				SELECT c.stock_code, c.corp_name, k.list_shrs, k.bas_dd
				FROM dart_corp c LEFT JOIN LATERAL (SELECT list_shrs, bas_dd FROM krx_daily k
				    WHERE k.isu_cd = c.stock_code AND k.bas_dd <= ? ORDER BY bas_dd DESC LIMIT 1) k ON true""").param(date)
				.query((rs, i) -> new Elements.Corp(rs.getString(2),
						new Elements.Listed(rs.getString(1), rs.getObject(3) == null ? null : rs.getLong(3)), rs.getString(4)))
				.list());
	}

	private JsonNode statements(String corp, Period p, String fs) {
		return dart.get("fnlttSinglAcntAll", Map.of("corp_code", corp, "bsns_year", "" + p.year(),
				"reprt_code", p.reprtCode(), "fs_div", fs), true);
	}

	private JsonNode periodic(String api, String corp, Period p) {
		return dart.get(api, Map.of("corp_code", corp, "bsns_year", "" + p.year(), "reprt_code", p.reprtCode()), true);
	}
}
