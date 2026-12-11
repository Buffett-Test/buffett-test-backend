package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.DartClient.rows;
import static com.buffetttest.data.dart.Elements.head;
import static com.buffetttest.data.dart.Elements.obj;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.buffetttest.data.dart.Metrics.Fin;
import com.buffetttest.data.dart.Metrics.Quarter;
import com.buffetttest.data.dart.Reports.Period;
import com.buffetttest.data.dart.Reports.Report;
import com.buffetttest.data.krx.Krx;
import com.buffetttest.data.krx.PriceHistory;

// A02: 시세·가치지표(valuation, E16)와 시세 추이(priceHistory, E17). 스냅샷 조립(A03)과 사전 선별(B02)이 쓴다.
// KRX 시세는 내부 계산용이며 공개 영역에 내보내지 않는다.
@RestController
public class ValuationController {

	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ValuationController.class);

	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;
	private static final ZoneOffset KST = ZoneOffset.ofHours(9);

	private final JdbcClient jdbc;
	private final DartClient dart;
	private final Krx krx;
	private final LabelController labels;
	private final ElementsController elements;

	ValuationController(JdbcClient jdbc, DartClient dart, Krx krx, LabelController labels, ElementsController elements) {
		this.labels = labels;
		this.elements = elements;
		this.jdbc = jdbc;
		this.dart = dart;
		this.krx = krx;
	}

	/** 5년 시세 추이에 필요한 KRX 일별 시세를 미리 받는다 (평일 × 2시장, 호출 간격 0.15초) */
	@PostMapping("/admin/krx/backfill")
	Map<String, Object> backfill(@RequestParam String from, @RequestParam String to) throws InterruptedException {
		return Map.of("calls", krx.backfill(LocalDate.parse(from, YMD), LocalDate.parse(to, YMD)));
	}

	/**
	 * 사전 선별(B02)용 배치: 현재 구성종목 전체의 screeningMetrics와 제외 조건 판정값.
	 * 정기보고서를 아직 수집하지 않았거나 시세가 없는 종목은 failed에 사유와 함께 남긴다
	 */
	@GetMapping("/v1/screening-metrics")
	Map<String, Object> screening(@RequestParam("priceDate") String requested, @RequestParam OffsetDateTime asOf) {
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
				// 업종코드·기업 유형(결정 기록 26절): 업종코드 규칙 → 승인된 A06 라벨로 일반·사이클 보정(25절) → 상장 지분·영업손실로 지주·적자 성장.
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
				row.put("companyType", Industry.refine(type, code, c.get("name"), stakeRatio, operatingIncome(val.get("screeningMetrics"))));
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
		return obj("priceDate", trade.toString(), "asOf", asOf.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")),
				"companies", companies, "failed", failed);
	}

	/** priceDate: 배치 공통 종가 거래일(YYYYMMDD). asOf: 자료 마감(예 2026-12-19T09:00:00+09:00) */
	@GetMapping("/v1/valuation")
	public Map<String, Object> valuation(@RequestParam String stockCode, @RequestParam("priceDate") String requested, @RequestParam OffsetDateTime asOf) {
		// 목요일이 휴장이면 직전 거래일 종가 (결정 기록 16절)
		String priceDate = krx.tradingDay(requested);
		// 공시는 접수일 다음 날 00:00에 가용했다고 보므로 마감 전날까지 접수된 보고서를 쓴다
		String baseDate = asOf.atZoneSameInstant(KST).toLocalDate().minusDays(1).format(YMD);
		String corp = jdbc.sql("SELECT corp_code FROM dart_corp WHERE stock_code = ?").param(stockCode).query(String.class).optional()
				.orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "고유번호 없음: " + stockCode));
		List<Map<String, String>> saved = jdbc.sql("SELECT rcept_no, report_nm, rcept_dt FROM dart_report WHERE corp_code = ?").param(corp)
				.query((rs, i) -> Map.of("rcept_no", rs.getString(1), "report_nm", rs.getString(2), "rcept_dt", rs.getString(3))).list();
		TreeMap<Period, Report> got = Reports.periods(saved, baseDate);
		Reports.Picked p = Reports.pick(got);
		String fs = p == null ? null : jdbc.sql("SELECT fs_div FROM dart_report WHERE rcept_no = ?").param(got.get(p.latest()).rceptNo())
				.query(String.class).optional().orElse(null);
		if (fs == null) {
			throw new ResponseStatusException(CONFLICT, "수집 전. POST /admin/dart/collect?stockCode=" + stockCode + "&baseDate=" + baseDate);
		}
		Map<String, Object> market = market(stockCode, priceDate);

		List<Map<String, Object>> issues = new ArrayList<>(), sources = new ArrayList<>();
		Map<String, String> ids = new LinkedHashMap<>(); // 접수번호 → sourceId
		java.util.function.BiFunction<Period, String, List<Map<String, String>>> st = (period, label) -> {
			List<Map<String, String>> rows = Elements.beforeDeadline(Elements.statementsOrSeparate(div -> rows(dart.get("fnlttSinglAcntAll",
					Map.of("corp_code", corp, "bsns_year", "" + period.year(), "reprt_code", period.reprtCode(), "fs_div", div), true)),
					fs, label, issues), baseDate, label, issues);
			String no = rows.isEmpty() ? null : rows.getFirst().get("rcept_no");
			if (no != null && !ids.containsKey(no)) {
				ids.put(no, "S" + (sources.size() + 1));
				Report r = got.getOrDefault(period, new Report(no, "사업보고서 (" + period + ")", no.substring(0, 8)));
				sources.add(ElementsController.source(ids.get(no), period, r));
			}
			return rows;
		};

		// 연간 5개 사업연도: 최신 사업보고서(t, t−1, t−2) + t−3 사업보고서(t−3, t−4)
		Period fy = p.annual(), old = new Period(fy.year() - 3, 12);
		List<Map<String, String>> annual = st.apply(fy, "fnlttSinglAcntAll " + fy);
		List<Map<String, String>> older = st.apply(old, "fnlttSinglAcntAll " + old);
		List<Fin> years = new ArrayList<>();
		String[][] cols = {{"thstrm_amount", "0"}, {"frmtrm_amount", "1"}, {"bfefrmtrm_amount", "2"}};
		for (String[] c : cols) {
			Fin f = Metrics.fin("FY" + (fy.year() - Integer.parseInt(c[1])), annual, c[0], c[0], c[0]);
			if (f.revenue() != null || f.equity() != null) {
				years.add(f);
			}
		}
		// t−3 사업보고서 재무가 OpenDART에 없으면(예: KB금융 2022) t−2 사업보고서의 전기·전전기 열로 채운다
		String[][] olderCols = {{"thstrm_amount", "3"}, {"frmtrm_amount", "4"}};
		if (older.isEmpty()) {
			Period twoBack = new Period(fy.year() - 2, 12);
			older = st.apply(twoBack, "fnlttSinglAcntAll " + twoBack);
			olderCols = new String[][] {{"frmtrm_amount", "3"}, {"bfefrmtrm_amount", "4"}};
		}
		for (String[] c : olderCols) {
			Fin f = Metrics.fin("FY" + (fy.year() - Integer.parseInt(c[1])), older, c[0], c[0], c[0]);
			if (f.revenue() != null || f.equity() != null) {
				years.add(f);
			}
		}

		// 최근 4분기와 최근 분기말
		Period latest = p.latest();
		String latestLabel = latest.month() == 12 ? "FY" + latest.year() : latest.year() + "Q" + latest.month() / 3;
		Fin ttm = years.isEmpty() ? null : years.getFirst();
		if (latest.month() != 12) {
			List<Map<String, String>> q = st.apply(latest, "fnlttSinglAcntAll " + latest);
			String cumIs = latest.month() == 3 ? "thstrm_amount" : "thstrm_add_amount";
			Fin cum = Metrics.fin(latestLabel, q, cumIs, "thstrm_amount", "thstrm_amount");
			Fin prior = Metrics.fin((latest.year() - 1) + "Q" + latest.month() / 3, q, "frmtrm_add_amount", null, "frmtrm_amount");
			ttm = ttm == null ? null : Metrics.ttm(ttm, cum, prior);
		}
		if (ttm == null) {
			throw new ResponseStatusException(CONFLICT, "사업보고서 재무 없음: " + stockCode);
		}
		List<Quarter> quarters = new ArrayList<>();
		Period qp = latest;
		for (int i = 0; i < 4; i++) {
			Period q3 = new Period(qp.year(), 9);
			quarters.add(got.containsKey(qp) ? Metrics.quarter(qp, st.apply(qp, "fnlttSinglAcntAll " + qp),
					qp.month() == 12 && got.containsKey(q3) ? st.apply(q3, "fnlttSinglAcntAll " + q3) : null)
					: new Quarter(qp.year() + "Q" + qp.month() / 3, new Metrics.Flow(null, null, null), new Metrics.Flow(null, null, null)));
			qp = qp.month() == 3 ? new Period(qp.year() - 1, 12) : new Period(qp.year(), qp.month() - 3);
		}

		String basis = fs.equals("CFS") ? "연결" : "별도";
		Map<String, Object> metrics = Metrics.build((Long) market.get("marketCap"), ttm, latestLabel, years, quarters, basis);

		// KRX 출처. Open API 시세는 다음 영업일 08:00에 갱신된다(KRX FAQ, 결정 기록 14절)
		String krxId = "S" + (sources.size() + 1);
		LocalDate trade = LocalDate.parse(priceDate, YMD), next = trade.plusDays(1);
		while (next.getDayOfWeek() == DayOfWeek.SATURDAY || next.getDayOfWeek() == DayOfWeek.SUNDAY) {
			next = next.plusDays(1);
		}
		LocalDate from = trade.minusYears(5).minusDays(10);
		List<PriceHistory.Day> history = krx.history(stockCode, from, priceDate);
		// ponytail: 다음 평일을 가용 시각으로 본다. 그날이 휴장일이면 실제 공개는 더 늦다
		sources.add(obj("sourceId", krxId, "kind", "KRX_PRICE", "versionId", "krx-" + stockCode + "-" + priceDate,
				"observationDate", trade.toString(), "availability", obj("availableBy", next + "T08:00:00+09:00", "method", "SOURCE_RECORD",
						"recordRef", "records/krx/" + priceDate + "/" + stockCode)));

		List<String> dartIds = new ArrayList<>(ids.values()), all = new ArrayList<>(dartIds);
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
		fieldSources.put("/sections/priceHistory", List.of(krxId));

		return obj("companyId", stockCode, "asOf", asOf.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")), "priceDate", trade.toString(),
				"basis", obj("consolidation", fs.equals("CFS") ? "CONSOLIDATED" : "SEPARATE", "currency", "KRW", "amountUnit", "WON"),
				"sources", sources, "fieldSources", fieldSources,
				"sections", obj("valuation", valuation, "priceHistory", priceHistory), "issues", issues);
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

	@SuppressWarnings("unchecked")
	private static Long operatingIncome(Object screeningMetrics) {
		return ((List<Map<String, Object>>) screeningMetrics).stream().filter(m -> "OPERATING_INCOME".equals(m.get("name")))
				.map(m -> m.get("value") instanceof Number n ? n.longValue() : null).filter(java.util.Objects::nonNull).findFirst().orElse(null);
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
