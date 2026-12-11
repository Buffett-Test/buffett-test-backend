package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.Elements.obj;
import static com.buffetttest.data.krx.PriceHistory.ratio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * 스냅샷 valuation 절의 screeningMetrics(사전 선별용)와 annualMetrics(Small 공통표, 최근 확정 사업연도).
 * 정의는 결정 기록 16절. 값을 확인할 수 없으면 value는 null, reason에 사유.
 */
final class Metrics {

	private Metrics() {}

	/** 한 기간의 재무. 손익·현금흐름은 그 기간 값, 재무상태는 기말. ni·eqOwn은 controlling이면 지배주주 귀속 */
	record Fin(String period, boolean controlling, Long revenue, Long op, Long ni, Long eqOwn, Long equity, Long liabilities,
			Long borrowings, Long cash, Long cfo, Long capex, Long tax, Long pretax, Long da, Long interestPaid) {}

	record Flow(Long revenue, Long op, Long ni) {}

	/** 분기 단독 손익과 전년 동기 */
	record Quarter(String period, Flow now, Flow prior) {}

	// ── 재무제표 행 → 입력 ─────────────────────────────────

	static final Elements.Account TAX = new Elements.Account(List.of("IS", "CIS"), List.of("ifrs-full_IncomeTaxExpenseContinuingOperations"),
			List.of("법인세비용", "법인세비용(수익)", "법인세수익(비용)"));
	static final Elements.Account PRETAX = new Elements.Account(List.of("IS", "CIS"), List.of("ifrs-full_ProfitLossBeforeTax"),
			List.of("법인세비용차감전순이익", "법인세비용차감전순이익(손실)"));
	private static final Pattern DA_NAME = Pattern.compile("(유형자산|사용권자산|투자부동산)?감가상각비|(무형자산|사용권자산)상각비");

	/**
	 * 현금흐름표 조정 항목의 감가상각비·상각비. 합계 행이 있으면 그것만, 없으면 항목 합. 없으면 null.
	 * ponytail: 이름 규칙. 상위 행과 하위 행을 함께 표시하는 회사는 이중 합산될 수 있다
	 */
	static Long depreciation(List<Map<String, String>> rows, String field) {
		Long sum = null;
		for (Map<String, String> r : rows) {
			Long v = Elements.num(r.get(field));
			String id = r.getOrDefault("account_id", "");
			if (!"CF".equals(r.get("sj_div")) || v == null) {
				continue;
			}
			if (id.endsWith("AdjustmentsForDepreciationAndAmortisationExpense")) {
				return v;
			}
			if (id.endsWith("AdjustmentsForDepreciationExpense") || id.endsWith("AdjustmentsForAmortisationExpense")
					|| DA_NAME.matcher(r.getOrDefault("account_nm", "").replace(" ", "")).matches()) {
				sum = (sum == null ? 0 : sum) + v;
			}
		}
		return sum;
	}

	/** 현금흐름표 이자의 지급(영업·재무 분류 합, 절댓값) */
	static Long interestPaid(List<Map<String, String>> rows, String field) {
		Long sum = null;
		for (Map<String, String> r : rows) {
			Long v = Elements.num(r.get(field));
			if ("CF".equals(r.get("sj_div")) && v != null && (r.getOrDefault("account_id", "").contains("InterestPaidClassifiedAs")
					|| r.getOrDefault("account_nm", "").replace(" ", "").matches("이자(의)?지급(\\(.*\\))?"))) {
				sum = (sum == null ? 0 : sum) + Math.abs(v);
			}
		}
		return sum;
	}

	/** 한 기간의 Fin. is·bs·cf는 각 재무제표에서 읽을 필드 */
	static Fin fin(String period, List<Map<String, String>> st, String is, String bs, String cf) {
		Long niOwn = Elements.pick(st, Elements.NI_OWN, is), eqOwn = Elements.pick(st, Elements.EQ_OWN, bs);
		Long equity = Elements.pick(st, Elements.EQ, bs), capex = Elements.pick(st, Elements.CAPEX, cf);
		return new Fin(period, niOwn != null, Elements.pick(st, Elements.REVENUE, is), Elements.pick(st, Elements.OP, is),
				niOwn != null ? niOwn : Elements.pick(st, Elements.NI, is), eqOwn != null ? eqOwn : equity, equity,
				Elements.pick(st, Elements.DEBT, bs), Elements.borrowings(st, bs), Elements.pick(st, Elements.CASH, bs),
				Elements.pick(st, Elements.CFO, cf), capex == null ? null : Math.abs(capex), Elements.pick(st, TAX, is),
				Elements.pick(st, PRETAX, is), depreciation(st, cf), interestPaid(st, cf));
	}

	private static Long plus(Long a, Long b, Long c) {
		return a == null || b == null || c == null ? null : a + b - c;
	}

	/** 최근 4분기 = 사업연도 + 올해 누계 − 전년 동기 누계. 재무상태는 올해 분기말. cum이 null이면(최신이 사업보고서) fy 그대로 */
	static Fin ttm(Fin fy, Fin cum, Fin prior) {
		if (cum == null) {
			return fy;
		}
		int y = Integer.parseInt(cum.period().substring(0, 4)), q = cum.period().charAt(5) - '0';
		String label = (y - 1) + "Q" + (q + 1) + "~" + cum.period();
		return new Fin(label, fy.controlling() && cum.controlling(), plus(fy.revenue(), cum.revenue(), prior.revenue()),
				plus(fy.op(), cum.op(), prior.op()), plus(fy.ni(), cum.ni(), prior.ni()), cum.eqOwn(), cum.equity(),
				cum.liabilities(), cum.borrowings(), cum.cash(), plus(fy.cfo(), cum.cfo(), prior.cfo()),
				plus(fy.capex(), cum.capex(), prior.capex()), plus(fy.tax(), cum.tax(), prior.tax()),
				plus(fy.pretax(), cum.pretax(), prior.pretax()), plus(fy.da(), cum.da(), prior.da()),
				plus(fy.interestPaid(), cum.interestPaid(), prior.interestPaid()));
	}

	private static Flow flow(List<Map<String, String>> st, String field) {
		Long own = Elements.pick(st, Elements.NI_OWN, field);
		return new Flow(Elements.pick(st, Elements.REVENUE, field), Elements.pick(st, Elements.OP, field),
				own != null ? own : Elements.pick(st, Elements.NI, field));
	}

	private static Flow minus(Flow a, Flow b) {
		Function<Function<Flow, Long>, Long> d = f -> f.apply(a) == null || f.apply(b) == null ? null : f.apply(a) - f.apply(b);
		return new Flow(d.apply(Flow::revenue), d.apply(Flow::op), d.apply(Flow::ni));
	}

	/**
	 * 분기 단독 손익과 전년 동기. 분기·반기보고서 손익 thstrm_amount는 석 달, frmtrm_q_amount는 전년 석 달
	 * (1분기는 누계 필드만 채우는 회사가 있음). 4분기는 사업보고서에서 같은 해 3분기 누계(q3)를 뺀다
	 */
	static Quarter quarter(Reports.Period p, List<Map<String, String>> st, List<Map<String, String>> q3) {
		String label = p.year() + "Q" + p.month() / 3;
		if (p.month() == 12) {
			Flow none = new Flow(null, null, null);
			return q3 == null ? new Quarter(label, none, none)
					: new Quarter(label, minus(flow(st, "thstrm_amount"), flow(q3, "thstrm_add_amount")),
							minus(flow(st, "frmtrm_amount"), flow(q3, "frmtrm_add_amount")));
		}
		Flow prior = flow(st, "frmtrm_q_amount");
		if (p.month() == 3 && prior.op() == null) {
			prior = flow(st, "frmtrm_add_amount");
		}
		return new Quarter(label, flow(st, "thstrm_amount"), prior);
	}

	static final double STATUTORY_TAX = 0.242;

	/** 유효세율을 0~50%로 자른다. 세전 적자이거나 값이 없으면 법정 최고세율 */
	static double taxRate(Long tax, Long pretax) {
		if (tax == null || pretax == null || pretax <= 0) {
			return STATUTORY_TAX;
		}
		return Math.max(0, Math.min(0.5, (double) tax / pretax));
	}

	private static Map<String, Object> m(String name, Object value, String period, String type, String unit, String scope,
			String formula, String reason) {
		Map<String, Object> out = obj("name", name, "value", value instanceof Double v ? ratio(v) : value, "period", period,
				"periodType", type, "unit", unit, "scope", scope, "formula", formula);
		if (value == null) {
			out.put("reason", reason);
		}
		return out;
	}

	private static Double div(Long a, Long b) {
		return a == null || b == null || b == 0 ? null : (double) a / b;
	}

	private static String scope(String basis, Fin f) {
		return basis + (f.controlling() ? " 지배주주" : " 전체(지배주주 값 없음)");
	}

	private static Long netDebt(Fin f) {
		return f.borrowings() == null || f.cash() == null ? null : f.borrowings() - f.cash();
	}

	private static Long investedCapital(Fin f) {
		return f.equity() == null || f.borrowings() == null || f.cash() == null ? null : f.equity() + f.borrowings() - f.cash();
	}

	private static Double roic(Fin f) {
		Long ic = investedCapital(f);
		return f.op() == null || ic == null || ic <= 0 ? null : f.op() * (1 - taxRate(f.tax(), f.pretax())) / ic;
	}

	private static Double margin(Long op, Long revenue) {
		return revenue == null || revenue <= 0 ? null : div(op, revenue);
	}

	/** PER: 순이익 적자·값 없음은 null */
	private static Map<String, Object> per(long cap, Long ni, String period, String type, String scope, String formula) {
		String reason = ni == null ? "순이익 값 없음" : ni <= 0 ? "순이익 적자(" + ni + "원)" : null;
		return m("PER", reason == null ? (double) cap / ni : null, period, type, "MULTIPLE", scope, formula, reason);
	}

	private static Map<String, Object> pbr(long cap, Long eq, String period, String type, String scope, String formula) {
		String reason = eq == null ? "자본 값 없음" : eq <= 0 ? "자본잠식(" + eq + "원)" : null;
		return m("PBR", reason == null ? (double) cap / eq : null, period, type, "MULTIPLE", scope, formula, reason);
	}

	private static Map<String, Object> ebitda(String name, Long numerator, Fin f, String period, String scope, String formula) {
		Long ebitda = f.op() == null || f.da() == null ? null : f.op() + f.da();
		String reason = f.da() == null ? "구조화 현금흐름표에 감가상각비 행 없음(주석에만 있는 회사)"
				: f.op() == null ? "영업이익 값 없음"
				: numerator == null ? "순차입금 값 없음" : ebitda <= 0 ? "EBITDA 0 이하" : null;
		return m(name, reason == null ? (double) numerator / ebitda : null, period, "FY", "MULTIPLE", scope, formula, reason);
	}

	static Map<String, Object> build(long cap, Fin ttm, String latestPeriod, List<Fin> annual, List<Quarter> quarters, String basis) {
		List<Map<String, Object>> annualMetrics = new ArrayList<>(), screening = new ArrayList<>();
		Fin fy = annual.isEmpty() ? null : annual.getFirst();

		// ── annualMetrics: 최근 확정 사업연도 ──
		if (fy != null) {
			String p = fy.period(), s = scope(basis, fy);
			Fin before = annual.size() > 1 ? annual.get(1) : null;
			annualMetrics.add(per(cap, fy.ni(), p, "FY", s, "시가총액 ÷ " + p + " 순이익"));
			annualMetrics.add(pbr(cap, fy.eqOwn(), p, "FY", s, "시가총액 ÷ " + p + " 기말 자본"));
			Long avgEq = before == null || before.eqOwn() == null || fy.eqOwn() == null ? null : (fy.eqOwn() + before.eqOwn()) / 2;
			annualMetrics.add(m("ROE", avgEq == null || avgEq <= 0 ? null : div(fy.ni(), avgEq), p, "FY", "RATIO", s,
					"순이익 ÷ 기초·기말 평균 자본", avgEq == null ? "기초 자본 값 없음" : "평균 자본 0 이하 또는 순이익 값 없음"));
			annualMetrics.add(m("ROIC", roic(fy), p, "FY", "RATIO", basis,
					"영업이익 × (1 − 유효세율 " + ratio(taxRate(fy.tax(), fy.pretax())) + ") ÷ (자본총계 + 차입금 − 현금)", "영업이익·투하자본 값 없음 또는 투하자본 0 이하"));
			Long fcf = fy.cfo() == null || fy.capex() == null ? null : fy.cfo() - fy.capex();
			annualMetrics.add(m("FCF_YIELD", fcf == null ? null : (double) fcf / cap, p, "FY", "RATIO", basis,
					"(영업현금흐름 − 유형자산 취득) ÷ 시가총액", "영업현금흐름·유형자산 취득 값 없음"));
			annualMetrics.add(ebitda("NET_DEBT_TO_EBITDA", netDebt(fy), fy, p, basis, "(차입금·사채 − 현금) ÷ (영업이익 + 감가상각비·상각비)"));
			Long nd = netDebt(fy);
			annualMetrics.add(ebitda("EV_TO_EBITDA", nd == null ? null : cap + nd, fy, p, basis, "(시가총액 + 순차입금) ÷ (영업이익 + 감가상각비·상각비)"));
		}

		// ── screeningMetrics: 최근 4분기·최근 분기말 ──
		String t = ttm.period(), s = scope(basis, ttm);
		screening.add(per(cap, ttm.ni(), t, "TTM", s, "시가총액 ÷ 최근 4분기 순이익"));
		screening.add(pbr(cap, ttm.eqOwn(), latestPeriod, "QUARTER", s, "시가총액 ÷ " + latestPeriod + " 기말 자본"));
		screening.add(m("ROE", ttm.eqOwn() == null || ttm.eqOwn() <= 0 ? null : div(ttm.ni(), ttm.eqOwn()), t, "TTM", "RATIO", s,
				"최근 4분기 순이익 ÷ " + latestPeriod + " 기말 자본", "자본잠식 또는 값 없음"));
		screening.add(m("OPERATING_INCOME", ttm.op(), t, "TTM", "KRW", basis, "최근 4분기 영업이익", "영업이익 값 없음"));
		screening.add(m("NET_INCOME_TO_OPERATING_INCOME", ttm.op() == null || ttm.op() <= 0 ? null : div(ttm.ni(), ttm.op()), t, "TTM", "RATIO", s,
				"최근 4분기 순이익 ÷ 영업이익(크게 웃돌면 일회성 의심)", "영업이익 적자 또는 값 없음"));
		screening.add(m("TOTAL_EQUITY", ttm.equity(), latestPeriod, "QUARTER", "KRW", basis, latestPeriod + " 기말 자본총계", "자본총계 값 없음"));
		screening.add(m("DEBT_RATIO", ttm.equity() == null || ttm.equity() <= 0 ? null : div(ttm.liabilities(), ttm.equity()), latestPeriod,
				"QUARTER", "RATIO", basis, "부채총계 ÷ 자본총계", "자본잠식 또는 값 없음"));
		Fin base = annual.stream().filter(f -> !f.period().equals(latestPeriod) && !f.period().equals("FY" + latestPeriod)).findFirst().orElse(null);
		Double nowRatio = ttm.equity() == null || ttm.equity() <= 0 ? null : div(ttm.liabilities(), ttm.equity());
		Double baseRatio = base == null || base.equity() == null || base.equity() <= 0 ? null : div(base.liabilities(), base.equity());
		screening.add(m("DEBT_RATIO_CHANGE", nowRatio == null || baseRatio == null ? null : nowRatio - baseRatio, latestPeriod, "QUARTER", "RATIO",
				basis, "부채비율 − " + (base == null ? "직전 사업연도" : base.period()) + " 기말 부채비율", "비교할 부채비율 없음"));
		if (fy != null) {
			screening.add(m("INTEREST_COVERAGE", fy.interestPaid() == null || fy.interestPaid() == 0 ? null : div(fy.op(), Math.abs(fy.interestPaid())),
					fy.period(), "FY", "MULTIPLE", basis, "영업이익 ÷ 현금흐름표 이자의 지급", "이자 지급 없음 또는 값 없음"));
			screening.add(ebitda("NET_DEBT_TO_EBITDA", netDebt(fy), fy, fy.period(), basis, "(차입금·사채 − 현금) ÷ (영업이익 + 감가상각비·상각비)"));
		}

		// 5개 연도: 있는 연도만
		List<Fin> five = annual.subList(0, Math.min(5, annual.size()));
		String range = five.isEmpty() ? null : five.getLast().period() + "~" + five.getFirst().period();
		String years = five.size() + "개 연도";
		screening.add(m("ANNUAL_YEARS", (long) five.size(), range, "FY", "COUNT", basis, "연간 재무가 있는 사업연도 수(최대 5)", null));
		Double avgNi = avg(five, f -> f.ni() == null ? null : (double) f.ni());
		screening.add(m("PER_NORMALIZED_5Y", avgNi == null || avgNi <= 0 ? null : cap / avgNi, range, "FY_AVG", "MULTIPLE", s,
				"시가총액 ÷ " + years + " 평균 순이익", "평균 순이익 적자 또는 값 없음"));
		screening.add(m("ROIC_5Y_AVG", avg(five, Metrics::roic), range, "FY_AVG", "RATIO", basis, years + " ROIC 평균", "ROIC 값 없음"));
		Function<Fin, Double> opMargin = f -> margin(f.op(), f.revenue());
		screening.add(m("OPERATING_MARGIN_5Y_AVG", avg(five, opMargin), range, "FY_AVG", "RATIO", basis, years + " 영업이익률 평균", "매출·영업이익 값 없음"));
		screening.add(m("OPERATING_MARGIN_RANGE_5Y", spread(five, opMargin), range, "FY_AVG", "RATIO", basis, years + " 영업이익률 최고 − 최저", "두 해 이상 값 필요"));
		Double ttmMargin = margin(ttm.op(), ttm.revenue());
		List<Double> margins = five.stream().map(opMargin).filter(v -> v != null).toList();
		screening.add(m("OPERATING_MARGIN_PERCENTILE_5Y", ttmMargin == null || margins.isEmpty() ? null
				: (double) margins.stream().filter(v -> v <= ttmMargin).count() / margins.size(), t, "TTM", "RATIO", basis,
				"최근 4분기 영업이익률 이하인 연간 영업이익률의 비율(" + years + ")", "영업이익률 값 없음"));
		Function<Fin, Double> roe = f -> f.eqOwn() == null || f.eqOwn() <= 0 ? null : div(f.ni(), f.eqOwn());
		screening.add(m("ROE_5Y_AVG", avg(five, roe), range, "FY_AVG", "RATIO", s, years + " 순이익 ÷ 기말 자본 평균", "ROE 값 없음"));
		screening.add(m("ROE_RANGE_5Y", spread(five, roe), range, "FY_AVG", "RATIO", s, years + " ROE 최고 − 최저", "두 해 이상 값 필요"));
		screening.add(count("OPERATING_PROFIT_YEARS_5Y", five, f -> f.op() != null && f.op() > 0, range, basis, "영업이익 흑자 연수(" + years + ")"));
		screening.add(count("NET_INCOME_POSITIVE_YEARS_5Y", five, f -> f.ni() != null && f.ni() > 0, range, s, "순이익 흑자 연수(" + years + ")"));
		screening.add(count("FCF_POSITIVE_YEARS_5Y", five, f -> f.cfo() != null && f.capex() != null && f.cfo() - f.capex() > 0, range, basis,
				"영업현금흐름 − 유형자산 취득 흑자 연수(" + years + ")"));
		long cfoSum = five.stream().filter(f -> f.cfo() != null && f.ni() != null).mapToLong(Fin::cfo).sum();
		long niSum = five.stream().filter(f -> f.cfo() != null && f.ni() != null).mapToLong(Fin::ni).sum();
		screening.add(m("CFO_TO_NET_INCOME_5Y", niSum <= 0 ? null : (double) cfoSum / niSum, range, "FY_AVG", "RATIO", s,
				years + " 영업현금흐름 합 ÷ 순이익 합", "순이익 합 0 이하 또는 값 없음"));
		screening.add(count("CFO_NEGATIVE_LAST2", five.subList(0, Math.min(2, five.size())), f -> f.cfo() != null && f.cfo() < 0,
				five.isEmpty() ? null : five.getFirst().period(), basis, "최근 2개 사업연도 중 영업현금흐름 적자 연수"));

		// 실적 개선: 분기 단독, 전년 동기 대비
		Quarter last = quarters.isEmpty() ? null : quarters.getFirst();
		String qp = last == null ? latestPeriod : last.period();
		Double nowMargin = last == null ? null : margin(last.now().op(), last.now().revenue());
		Double priorMargin = last == null ? null : margin(last.prior().op(), last.prior().revenue());
		screening.add(m("OPERATING_MARGIN_CHANGE_YOY", nowMargin == null || priorMargin == null ? null : nowMargin - priorMargin, qp, "QUARTER",
				"RATIO", basis, "분기 영업이익률 − 전년 동기 영업이익률", "분기 단독 값 없음"));
		Double growth = last == null || last.prior().revenue() == null || last.prior().revenue() <= 0 ? null
				: div(last.now().revenue(), last.prior().revenue());
		screening.add(m("REVENUE_GROWTH_YOY", growth == null ? null : growth - 1, qp, "QUARTER", "RATIO", basis,
				"분기 매출 ÷ 전년 동기 매출 − 1", "분기 단독 값 없음"));
		List<Quarter> four = quarters.subList(0, Math.min(4, quarters.size()));
		boolean full = four.size() == 4 && four.stream().allMatch(q -> q.now().op() != null && q.prior().op() != null);
		String qRange = four.isEmpty() ? null : four.getLast().period() + "~" + four.getFirst().period();
		screening.add(m("IMPROVED_QUARTERS_4Q", full ? four.stream().filter(q -> q.now().op() > q.prior().op()).count() : null, qRange,
				"QUARTER", "COUNT", basis, "최근 4분기 중 영업이익이 전년 동기보다 늘어난 분기 수", "최근 4분기 단독 값이 모두 있어야 함"));
		screening.add(m("DECLINED_QUARTERS_4Q", full ? four.stream().filter(q -> q.now().op() < q.prior().op()).count() : null, qRange,
				"QUARTER", "COUNT", basis, "최근 4분기 중 영업이익이 전년 동기보다 줄어든 분기 수", "최근 4분기 단독 값이 모두 있어야 함"));
		screening.add(m("PROFITABLE_QUARTERS_4Q", full ? four.stream().filter(q -> q.now().op() > 0).count() : null, qRange,
				"QUARTER", "COUNT", basis, "최근 4분기 중 영업이익 흑자 분기 수", "최근 4분기 단독 값이 모두 있어야 함"));

		return obj("screeningMetrics", screening, "annualMetrics", annualMetrics);
	}

	private static Map<String, Object> count(String name, List<Fin> fs, Predicate<Fin> p, String period, String scope, String formula) {
		return m(name, fs.isEmpty() ? null : fs.stream().filter(p).count(), period, "FY_AVG", "COUNT", scope, formula, "연간 재무 없음");
	}

	private static Double avg(List<Fin> fs, Function<Fin, Double> f) {
		List<Double> v = fs.stream().map(f).filter(x -> x != null).toList();
		return v.isEmpty() ? null : v.stream().mapToDouble(Double::doubleValue).average().orElseThrow();
	}

	private static Double spread(List<Fin> fs, Function<Fin, Double> f) {
		List<Double> v = fs.stream().map(f).filter(x -> x != null).toList();
		return v.size() < 2 ? null : v.stream().mapToDouble(Double::doubleValue).max().orElseThrow()
				- v.stream().mapToDouble(Double::doubleValue).min().orElseThrow();
	}
}
