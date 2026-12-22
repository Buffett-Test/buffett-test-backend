package com.buffetttest.data.valuation;

import static com.buffetttest.data.JsonDoc.head;
import static com.buffetttest.data.JsonDoc.obj;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.server.ResponseStatusException;
import com.buffetttest.data.dart.CompanyReports;
import com.buffetttest.data.dart.DartClient;
import com.buffetttest.data.dart.ElementsService;
import com.buffetttest.data.dart.Industry;
import com.buffetttest.data.krx.Krx;
import com.buffetttest.data.krx.PriceHistory;
import com.buffetttest.data.label.LabelService;
import com.buffetttest.data.label.Labels;
import com.buffetttest.data.valuation.Metrics.Fin;
import com.buffetttest.data.valuation.Metrics.Quarter;
import com.buffetttest.data.dart.Reports.Period;
import com.buffetttest.data.dart.Reports.Report;
import com.buffetttest.data.dart.Statement;


// A02: 시세·가치지표(valuation, E16)와 시세 추이(priceHistory, E17). 스냅샷 조립(A03)과 사전 선별(B02)이 쓴다.
// KRX 시세는 내부 계산용이며 공개 영역에 내보내지 않는다.
@Service
public class ValuationService {

	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ValuationService.class);

	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;
	private static final ZoneOffset KST = ZoneOffset.ofHours(9);

	private final JdbcClient jdbc;
	private final DartClient dart;
	private final Krx krx;
	private final LabelService labels;
	private final ElementsService elements;

	ValuationService(JdbcClient jdbc, DartClient dart, Krx krx, LabelService labels, ElementsService elements) {
		this.labels = labels;
		this.elements = elements;
		this.jdbc = jdbc;
		this.dart = dart;
		this.krx = krx;
	}

	/** 5년 시세 추이에 필요한 KRX 일별 시세를 미리 받는다 (평일 × 2시장, 호출 간격 0.15초) */
	Map<String, Object> backfill(String from, String to) throws InterruptedException {
		return Map.of("calls", krx.backfill(LocalDate.parse(from, YMD), LocalDate.parse(to, YMD)));
	}

	/**
	 * 사전 선별(B02)용 배치: 현재 구성종목 전체의 screeningMetrics와 제외 조건 판정값.
	 * 정기보고서를 아직 수집하지 않았거나 시세가 없는 종목은 failed에 사유와 함께 남긴다
	 */
	Map<String, Object> screening(String requested, OffsetDateTime asOf) {
		long started = System.nanoTime();
		String priceDate = krx.tradingDay(requested);
		LocalDate trade = LocalDate.parse(priceDate, YMD);
		List<Map<String, Object>> companies = new ArrayList<>(), failed = new ArrayList<>();
		List<Map<String, String>> members = jdbc.sql("SELECT stock_code, name, market FROM constituent WHERE end_date IS NULL ORDER BY market, stock_code")
				.query((rs, i) -> Map.of("stockCode", rs.getString(1), "name", rs.getString(2), "market", rs.getString(3))).list();
		for (Map<String, String> c : members) {
			try {
				Map<String, Object> v = valuation(c.get("stockCode"), priceDate, asOf);
				@SuppressWarnings("unchecked")
				Map<String, Object> sections = (Map<String, Object>) v.get("sections");
				@SuppressWarnings("unchecked")
				Map<String, Object> val = (Map<String, Object>) sections.get("valuation");
				Map<String, Object> row = obj("companyId", c.get("stockCode"), "name", c.get("name"), "market", c.get("market"));
				// 업종코드·기업 유형(결정 기록 26절): 업종코드 규칙 → 승인된 A06 라벨로 일반·사이클 보정(25절) → 상장 지분으로 지주.
				// 스냅샷에는 넣지 않는다
				String corp = jdbc.sql("SELECT corp_code FROM dart_corp WHERE stock_code = ?").param(c.get("stockCode")).query(String.class).single();
				row.putAll(Industry.of(dart, corp));
				Map<String, Object> label = labels.approved(corp);
				@SuppressWarnings("unchecked")
				List<Map<String, Object>> segments = label == null ? null : (List<Map<String, Object>>) label.get("segmentLabels");
				row.put("segmentLabels", segments);
				String code = (String) row.get("industryCode"), type = (String) row.get("companyType");
				if (segments != null) {
					type = Labels.companyType(type, segments);
				}
				Double stakeRatio = code != null && Industry.holdingLike(code, c.get("name"))
						? stakeRatio(elements.listedHoldings(corp, asOf.atZoneSameInstant(KST).toLocalDate().minusDays(1).format(YMD)), priceDate, (Long) val.get("marketCap"))
						: null;
				row.put("companyType", Industry.refine(type, code, c.get("name"), stakeRatio));
				// 거래정지 판정은 최근 5거래일만 있으면 된다. 5년 구간이 비어 priceHistory가 NOT_FOUND여도 준다(결정 기록 22절)
				Long zeroVolumeDays5 = PriceHistory.zeroVolumeDays5(krx.history(c.get("stockCode"), trade.minusDays(30), priceDate), priceDate,
						krx::missingDays);
				row.putAll(obj("marketCap", val.get("marketCap"), "zeroVolumeDays5", zeroVolumeDays5,
						"screeningMetrics", val.get("screeningMetrics"), "issues", v.get("issues")));
				companies.add(row);
			} catch (ResponseStatusException e) {
				failed.add(obj("companyId", c.get("stockCode"), "name", c.get("name"), "reason", e.getReason()));
			} catch (RuntimeException e) {
				// 한 기업의 예상 못 한 오류로 350곳 전체가 500이 되지 않게 그 기업만 실패로 남긴다
				log.error("사전 선별 지표 계산 실패: {}", c.get("stockCode"), e);
				failed.add(obj("companyId", c.get("stockCode"), "name", c.get("name"), "reason", "처리 오류: " + e));
			}
		}
		// 주간 평가 요청은 이 계산이 끝나야 응답한다(2026-12-21 W51 요청은 선별까지 약 81초): 이 계산의 몫을 남긴다
		log.info("Screening metrics {}: companies={}, failed={}, took={}ms", priceDate, companies.size(), failed.size(),
				(System.nanoTime() - started) / 1_000_000);
		return obj("priceDate", trade.toString(), "asOf", asOf.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")),
				"companies", companies, "failed", failed);
	}

	/** priceDate: 배치 공통 종가 거래일(YYYYMMDD). asOf: 자료 마감(예 2026-12-19T09:00:00+09:00) */
	public Map<String, Object> valuation(String stockCode, String requested, OffsetDateTime asOf) {
		// 출처 ID는 읽은 순서대로 붙는다: 연간 → 분기 재무 → KRX
		Valuing v = new Valuing(stockCode, requested, asOf);
		List<Fin> years = v.annualYears();
		Fin ttm = v.trailingTwelveMonths(years);
		Map<String, Object> metrics = Metrics.build((Long) v.market.get("marketCap"), ttm, v.latestLabel(), years, v.lastFourQuarters());
		return v.document(metrics);
	}

	/** 한 기업의 시가 지표를 만드는 동안 읽은 재무 출처와 정정본 기록을 함께 들고 다닌다 */
	private final class Valuing {

		private final String stockCode;
		private final OffsetDateTime asOf;
		private final String priceDate;
		private final String baseDate;
		private final CompanyReports reports;
		private final Map<String, Object> market;
		private final List<Map<String, Object>> issues = new ArrayList<>();
		private final List<Map<String, Object>> sources = new ArrayList<>();
		private final Map<String, String> ids = new LinkedHashMap<>(); // 접수번호 → sourceId
		private final Map<String, String> readFrom = new HashMap<>(); // 사업연도 → 그 값을 읽은 보고서의 sourceId

		Valuing(String stockCode, String requested, OffsetDateTime asOf) {
			this.stockCode = stockCode;
			this.asOf = asOf;
			// 기준일(금요일)이 휴장이면 직전 거래일 종가 (결정 기록 16·36절)
			priceDate = krx.tradingDay(requested);
			// 공시는 접수일 다음 날 00:00에 가용했다고 보므로 마감 전날까지 접수된 보고서를 쓴다
			baseDate = asOf.atZoneSameInstant(KST).toLocalDate().minusDays(1).format(YMD);
			reports = CompanyReports.load(jdbc, stockCode, baseDate);
			market = market(stockCode, priceDate);
		}

		/** 그 기간의 전체 재무제표. 처음 읽은 접수번호에 출처 ID를 붙인다 */
		private Statement statement(Period period) {
			Statement statement = Statement.load(dart, reports.corp(), reports.fs(), period, baseDate, issues);
			String no = statement.rceptNo();
			if (no != null && !ids.containsKey(no)) {
				ids.put(no, "S" + (sources.size() + 1));
				Report r = reports.got().getOrDefault(period, new Report(no, "사업보고서 (" + period + ")", no.substring(0, 8)));
				sources.add(ElementsService.source(ids.get(no), period, r));
			}
			return statement;
		}

		/** 연간 5개 사업연도: 최신 사업보고서(t, t−1, t−2) + t−3 사업보고서(t−3, t−4) */
		List<Fin> annualYears() {
			Period fy = reports.picked().annual(), old = new Period(fy.year() - 3, 12);
			Statement annual = statement(fy);
			Statement older = statement(old);
			List<Fin> years = new ArrayList<>();
			addYears(years, readFrom, ids.get(annual.rceptNo()), fy, annual, new String[][] {{"thstrm_amount", "0"}, {"frmtrm_amount", "1"}, {"bfefrmtrm_amount", "2"}});
			// t−3 사업보고서 재무가 OpenDART에 없으면(예: KB금융 2022) t−2 사업보고서의 전기·전전기 열로 채운다
			String[][] olderCols = {{"thstrm_amount", "3"}, {"frmtrm_amount", "4"}};
			if (older.isEmpty()) {
				older = statement(new Period(fy.year() - 2, 12));
				olderCols = new String[][] {{"frmtrm_amount", "3"}, {"bfefrmtrm_amount", "4"}};
			}
			addYears(years, readFrom, ids.get(older.rceptNo()), fy, older, olderCols);
			return years;
		}

		String latestLabel() {
			Period latest = reports.picked().latest();
			return latest.month() == 12 ? "FY" + latest.year() : latest.year() + "Q" + latest.month() / 3;
		}

		/** 최근 4분기 합. 최근 보고서가 사업보고서면 그 연도 값 */
		Fin trailingTwelveMonths(List<Fin> years) {
			Period latest = reports.picked().latest();
			Fin ttm = years.isEmpty() ? null : years.getFirst();
			if (latest.month() != 12) {
				Statement q = statement(latest);
				String cumIs = latest.month() == 3 ? "thstrm_amount" : "thstrm_add_amount";
				Fin cum = Metrics.fin(latestLabel(), q, cumIs, "thstrm_amount", "thstrm_amount");
				Fin prior = Metrics.fin((latest.year() - 1) + "Q" + latest.month() / 3, q, "frmtrm_add_amount", null, "frmtrm_amount");
				ttm = ttm == null ? null : Metrics.ttm(ttm, cum, prior);
			}
			if (ttm == null) {
				throw new ResponseStatusException(CONFLICT, "사업보고서 재무 없음: " + stockCode);
			}
			return ttm;
		}

		/** 최근 분기부터 거꾸로 4개. 그 분기 보고서가 없으면 값 없는 분기 */
		List<Quarter> lastFourQuarters() {
			List<Quarter> quarters = new ArrayList<>();
			Period qp = reports.picked().latest();
			for (int i = 0; i < 4; i++) {
				Period q3 = new Period(qp.year(), 9);
				quarters.add(reports.got().containsKey(qp) ? Metrics.quarter(qp, statement(qp),
						qp.month() == 12 && reports.got().containsKey(q3) ? statement(q3) : null)
						: new Quarter(qp.year() + "Q" + qp.month() / 3, Metrics.Flow.NONE, Metrics.Flow.NONE));
				qp = qp.month() == 3 ? new Period(qp.year() - 1, 12) : new Period(qp.year(), qp.month() - 3);
			}
			return quarters;
		}

		Map<String, Object> document(Map<String, Object> metrics) {
			// KRX 출처
			String krxId = "S" + (sources.size() + 1);
			LocalDate trade = LocalDate.parse(priceDate, YMD);
			LocalDate from = trade.minusYears(5).minusDays(10);
			List<PriceHistory.Day> history = krx.history(stockCode, from, priceDate);
			sources.add(obj("sourceId", krxId, "kind", "KRX_PRICE", "versionId", "krx-" + stockCode + "-" + priceDate,
					"observationDate", trade.toString(), "availability", obj("availableBy", priceAvailableBy(trade), "method", "SOURCE_RECORD",
							"recordRef", "records/krx/" + priceDate + "/" + stockCode)));

			List<String> all = new ArrayList<>(ids.values());
			all.add(krxId);
			Map<String, Object> valuation = head("E16", all, "PRESENT");
			valuation.putAll(market);
			valuation.put("sector", null); // 업종 라벨(A06) 뒤 채움
			valuation.put("sectorRank", null);
			valuation.putAll(metrics);
			int missing = krx.missingDays(from, trade);
			Map<String, Object> priceHistory = head("E17", List.of(krxId), history.isEmpty() || missing > 0 ? "NOT_FOUND" : "PRESENT");
			if (missing > 0) {
				priceHistory.put("reason", "KRX 시세 미수집 " + missing + "일. POST /admin/krx/backfill?from=" + from.format(YMD) + "&to=" + priceDate);
			} else if (!history.isEmpty()) {
				priceHistory.putAll(PriceHistory.section(history, priceDate));
				priceHistory.put("firstDate", LocalDate.parse(history.getFirst().date(), YMD).toString());
			}

			Map<String, Object> fieldSources = new LinkedHashMap<>();
			for (String f : List.of("close", "marketCap", "tradingVolume", "listedShares", "turnoverRate")) {
				fieldSources.put("/sections/valuation/" + f, List.of(krxId));
			}
			fieldSources.put("/sections/valuation/screeningMetrics", all);
			fieldSources.put("/sections/valuation/annualMetrics", all);
			@SuppressWarnings("unchecked")
			List<Map<String, Object>> history5y = (List<Map<String, Object>>) metrics.get("annualHistory");
			fieldSources.putAll(historySources(history5y, readFrom));
			fieldSources.put("/sections/priceHistory", List.of(krxId));

			return obj("companyId", stockCode, "asOf", asOf.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")), "priceDate", trade.toString(),
					"basis", reports.basis(), "sources", sources, "fieldSources", fieldSources,
					"sections", obj("valuation", valuation, "priceHistory", priceHistory), "issues", issues);
		}
	}

	/** 매출이나 자본이 있는 사업연도만 더하고, 어느 보고서에서 읽었는지 남긴다. cols: {읽을 열, 최근 사업연도에서 뺄 햇수} */
	static void addYears(List<Fin> years, Map<String, String> readFrom, String sourceId, Period fy, Statement statement, String[][] cols) {
		for (String[] c : cols) {
			Fin f = Metrics.fin("FY" + (fy.year() - Integer.parseInt(c[1])), statement, c[0], c[0], c[0]);
			if (f.revenue() != null || f.equity().total() != null) {
				years.add(f);
				readFrom.put(f.period(), sourceId);
			}
		}
	}

	static Map<String, Object> historySources(List<Map<String, Object>> history, Map<String, String> readFrom) {
		Map<String, Object> out = new LinkedHashMap<>();
		for (int i = 0; i < history.size(); i++) {
			out.put("/sections/valuation/annualHistory/" + i, List.of(readFrom.get((String) history.get(i).get("period"))));
		}
		return out;
	}

	static String priceAvailableBy(LocalDate trade) {
		return trade.plusDays(1) + "T08:00:00+09:00";
	}

	/** 상장 자회사 지분 시가(보유 주식 수 × priceDate 종가) ÷ 시가총액. 보유 목록이 없으면 null */
	private Double stakeRatio(List<Map<String, Object>> holdings, String priceDate, Long marketCap) {
		if (holdings == null || marketCap == null || marketCap == 0) {
			return null;
		}
		long value = 0;
		for (Map<String, Object> h : holdings) {
			Long close = jdbc.sql("SELECT close FROM krx_daily WHERE bas_dd = ? AND isu_cd = ?").params(priceDate, h.get("stockCode"))
					.query(Long.class).optional().orElse(null);
			if (close != null && h.get("shares") instanceof Number shares) {
				value += shares.longValue() * close;
			}
		}
		return (double) value / marketCap;
	}

	/** priceDate(거래일, tradingDay로 받아 둔 날) 종가·거래량·상장주식수와 시가총액(같은 회사 보통주·우선주 합) */
	private Map<String, Object> market(String stockCode, String priceDate) {
		Map<String, Object> row = jdbc.sql("SELECT close, volume, list_shrs FROM krx_daily WHERE bas_dd = ? AND isu_cd = ?")
				.params(priceDate, stockCode).query((rs, i) -> obj("close", rs.getLong(1), "tradingVolume", rs.getLong(2), "listedShares", rs.getLong(3)))
				.optional().orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "KRX 시세 없음: " + stockCode + " " + priceDate));
		// ponytail: 종목코드 앞 5자리로 우선주를 묶는다(실험 샘플과 같은 방식)
		Long cap = jdbc.sql("SELECT sum(mktcap) FROM krx_daily WHERE bas_dd = ? AND left(isu_cd, 5) = left(?, 5)")
				.params(priceDate, stockCode).query(Long.class).single();
		long volume = (Long) row.get("tradingVolume"), shares = (Long) row.get("listedShares");
		return obj("close", row.get("close"), "marketCap", cap, "tradingVolume", volume, "listedShares", shares,
				"turnoverRate", shares == 0 ? null : PriceHistory.ratio((double) volume / shares));
	}
}
