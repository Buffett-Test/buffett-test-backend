package com.buffetttest.data.valuation;

import static com.buffetttest.data.JsonDoc.obj;
import static com.buffetttest.data.krx.PriceHistory.ratio;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;
import com.buffetttest.data.dart.Account;
import com.buffetttest.data.dart.Reports;
import com.buffetttest.data.dart.Statement;

/**
 * 스냅샷 valuation 절의 screeningMetrics(사전 선별용)와 annualMetrics(Small 공통표, 최근 확정 사업연도).
 * 정의는 결정 기록 16절. 값을 확인할 수 없으면 value는 null, reason에 사유.
 */
final class Metrics {

	private Metrics() {}

	/** 순이익이나 자본. own은 지배주주 몫이고, 공시에 없으면 추정하지 않고 null로 둔다 */
	record Owned(Long total, Long own) {

		/** 지배주주 몫. 없으면 전체 */
		Long value() {
			return own != null ? own : total;
		}
	}

	/** 한 기간의 재무. 손익·현금흐름은 그 기간 값, 재무상태는 기말. separate면 별도 재무 */
	record Fin(String period, boolean separate, Long revenue, Long op, Owned ni, Owned equity, Long liabilities,
			Long borrowings, Long cash, Long cfo, Long capex, Long tax, Long pretax, Long interestPaid) {}

	record Flow(Long revenue, Long op) {

		static final Flow NONE = new Flow(null, null);
	}

	/** 분기 단독 손익과 전년 동기. mixed면 연결과 별도가 섞여 값을 비운 4분기 */
	record Quarter(String period, Flow now, Flow prior, boolean mixed) {

		Quarter(String period, Flow now, Flow prior) {
			this(period, now, prior, false);
		}
	}

	/** 지표가 쓴 재무의 범위. controlling이 null이면 순이익·자본의 귀속을 고르지 않는 지표 */
	private record Scope(boolean separate, Boolean controlling) {

		static Scope of(Fin f) {
			return new Scope(f.separate(), null);
		}

		static Scope of(Fin f, boolean controlling) {
			return new Scope(f.separate(), controlling);
		}

		/** 워커와 평가 서비스가 글자로 대조하는 문구 */
		String text() {
			return (separate ? "별도" : "연결") + (controlling == null ? "" : controlling ? " 지배주주" : " 전체(지배주주 값 없음)");
		}

		/** 별도 재무는 귀속을 나눌 필요가 없어 null */
		String attribution() {
			return separate ? null : Boolean.TRUE.equals(controlling) ? "CONTROLLING" : "TOTAL";
		}
	}

	private static final String BASIS_MIXED = "BASIS_MIXED", INSUFFICIENT_YEARS = "INSUFFICIENT_YEARS", ATTRIBUTION_MISSING = "ATTRIBUTION_MISSING",
			VALUE_MISSING = "VALUE_MISSING", NOT_MEANINGFUL = "NOT_MEANINGFUL", NO_INTEREST_PAID = "NO_INTEREST_PAID";

	/** 계산 결과. 값이 없으면 사유와 사유 코드가 있다. 공시에 값이 없는 것(missing)과 적자·자본잠식처럼 뜻이 없는 것(meaningless)을 나눈다 */
	private record Calc(Number value, String reason, String reasonCode) {

		static Calc of(Number value) {
			return new Calc(value, null, null);
		}

		static Calc missing(String reason) {
			return new Calc(null, reason, VALUE_MISSING);
		}

		static Calc meaningless(String reason) {
			return new Calc(null, reason, NOT_MEANINGFUL);
		}

		/** 값이 있으면 그 값, 없으면 missing */
		static Calc orMissing(Number value, String reason) {
			return value == null ? missing(reason) : of(value);
		}

		/** a ÷ b. 하나라도 없으면 missing, b가 0 이하면 meaningless */
		static Calc ratio(Long a, Long b, String missing, String meaningless) {
			return a == null || b == null ? missing(missing) : b <= 0 ? meaningless(meaningless) : of((double) a / b);
		}
	}

	/** 5년 지표를 내는 데 필요한 최소 연수(결정 기록 54절) */
	private static final int MIN_YEARS = 3;

	// ── 재무제표 행 → 입력 ─────────────────────────────────

	/** 한 기간의 Fin. is·bs·cf는 각 재무제표에서 읽을 필드 */
	static Fin fin(String period, Statement st, String is, String bs, String cf) {
		Long capex = cf == null ? null : st.capex(cf);
		return new Fin(period, st.separate(), st.pick(Account.REVENUE, is), st.pick(Account.OP, is),
				owned(st, Account.NI, Account.NI_OWN, is), owned(st, Account.EQ, Account.EQ_OWN, bs), st.pick(Account.DEBT, bs), st.borrowings(bs), st.pick(Account.CASH, bs),
				st.pick(Account.CFO, cf), capex, st.pick(Account.TAX, is),
				st.pick(Account.PRETAX, is), st.interestPaid(cf));
	}

	private static Owned owned(Statement st, Account total, Account own, String field) {
		return new Owned(st.pick(total, field), st.separate() ? null : st.pick(own, field));
	}

	private static Long plus(Long a, Long b, Long c) {
		return a == null || b == null || c == null ? null : a + b - c;
	}

	/**
	 * 최근 4분기 = 사업연도 + 올해 누계 − 전년 동기 누계. 재무상태는 올해 분기말. cum이 null이면(최신이 사업보고서) fy 그대로.
	 * 지배주주 몫은 세 기간에 모두 있을 때만 있다. 연결과 별도가 섞인 합은 build가 지표로 내지 않는다
	 */
	static Fin ttm(Fin fy, Fin cum, Fin prior) {
		if (cum == null) {
			return fy;
		}
		int y = Integer.parseInt(cum.period().substring(0, 4)), q = cum.period().charAt(5) - '0';
		String label = (y - 1) + "Q" + (q + 1) + "~" + cum.period();
		return new Fin(label, cum.separate(), plus(fy.revenue(), cum.revenue(), prior.revenue()), plus(fy.op(), cum.op(), prior.op()),
				new Owned(plus(fy.ni().total(), cum.ni().total(), prior.ni().total()), plus(fy.ni().own(), cum.ni().own(), prior.ni().own())), cum.equity(),
				cum.liabilities(), cum.borrowings(), cum.cash(), plus(fy.cfo(), cum.cfo(), prior.cfo()),
				plus(fy.capex(), cum.capex(), prior.capex()), plus(fy.tax(), cum.tax(), prior.tax()),
				plus(fy.pretax(), cum.pretax(), prior.pretax()),
				plus(fy.interestPaid(), cum.interestPaid(), prior.interestPaid()));
	}

	private static Flow flow(Statement st, String field) {
		return new Flow(st.pick(Account.REVENUE, field), st.pick(Account.OP, field));
	}

	private static Flow minus(Flow a, Flow b) {
		Function<Function<Flow, Long>, Long> d = f -> f.apply(a) == null || f.apply(b) == null ? null : f.apply(a) - f.apply(b);
		return new Flow(d.apply(Flow::revenue), d.apply(Flow::op));
	}

	/**
	 * 분기 단독 손익과 전년 동기. 분기·반기보고서 손익 thstrm_amount는 석 달, frmtrm_q_amount는 전년 석 달
	 * (1분기는 누계 필드만 채우는 회사가 있음). 4분기는 사업보고서에서 같은 해 3분기 누계(q3)를 뺀다.
	 * 두 보고서의 연결·별도가 다르면 빼지 않는다
	 */
	static Quarter quarter(Reports.Period p, Statement st, Statement q3) {
		String label = p.year() + "Q" + p.month() / 3;
		if (p.month() == 12) {
			boolean mixed = q3 != null && !st.isEmpty() && !q3.isEmpty() && st.separate() != q3.separate();
			return q3 == null || mixed ? new Quarter(label, Flow.NONE, Flow.NONE, mixed)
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

	private static Map<String, Object> m(String name, Calc calc, String period, String type, String unit, Scope scope, String formula) {
		Object value = calc.value();
		Map<String, Object> out = obj("name", name, "value", value instanceof Double v ? ratio(v) : value, "period", period,
				"periodType", type, "unit", unit, "scope", scope.text(), "attribution", scope.attribution(), "formula", formula);
		if (value == null) {
			withhold(out, calc.reason(), calc.reasonCode());
		}
		return out;
	}

	/** 값을 내지 않는 지표. 사유와 코드를 남긴다 */
	private static void withhold(Map<String, Object> metric, String reason, String reasonCode) {
		metric.put("value", null);
		metric.put("reason", reason);
		metric.put("reasonCode", reasonCode);
	}

	private static Map<String, Object> excluded(Fin f, String reasonCode) {
		return obj("period", f.period(), "reasonCode", reasonCode);
	}

	private static Long investedCapital(Fin f) {
		Long equity = f.equity().total();
		return equity == null || f.borrowings() == null || f.cash() == null ? null : equity + f.borrowings() - f.cash();
	}

	private static Calc roic(Fin f) {
		Long ic = investedCapital(f);
		return f.op() == null || ic == null ? Calc.missing("영업이익·투하자본 값 없음")
				: ic <= 0 ? Calc.meaningless("투하자본 0 이하") : Calc.of(f.op() * (1 - taxRate(f.tax(), f.pretax())) / ic);
	}

	private static Calc margin(Long op, Long revenue) {
		return Calc.ratio(op, revenue, "매출·영업이익 값 없음", "매출 0 이하");
	}

	private static Calc per(long cap, Long ni) {
		return Calc.ratio(cap, ni, "순이익 값 없음", "순이익 적자(" + ni + "원)");
	}

	private static Calc pbr(long cap, Long equity) {
		return Calc.ratio(cap, equity, "자본 값 없음", "자본잠식(" + equity + "원)");
	}

	/** 순이익 ÷ 기말 자본. 순이익과 자본의 귀속을 맞춘다 */
	private static Calc roe(Fin f, boolean controlling) {
		Function<Owned, Long> side = controlling ? Owned::own : Owned::total;
		return Calc.ratio(side.apply(f.ni()), side.apply(f.equity()), "순이익·자본 값 없음", "자본잠식");
	}

	private static Calc debtRatio(Fin f) {
		return Calc.ratio(f.liabilities(), f.equity().total(), "부채·자본 값 없음", "자본잠식");
	}

	/** a − b. 값이 없는 쪽이 있으면 그 사유 */
	private static Calc difference(Calc a, Calc b) {
		return a.value() == null ? a : b.value() == null ? b : Calc.of(a.value().doubleValue() - b.value().doubleValue());
	}

	private static Calc interestCoverage(Fin f) {
		if (f.interestPaid() != null && f.interestPaid() == 0) {
			return new Calc(null, "이자 지급 없음", NO_INTEREST_PAID);
		}
		return Calc.ratio(f.op(), f.interestPaid(), "영업이익·이자 지급 값 없음", null); // 이자 지급은 절댓값이라 0보다 크다
	}

	static Map<String, Object> build(long cap, Fin ttm, String latestPeriod, List<Fin> annual, List<Quarter> quarters) {
		List<Map<String, Object>> screening = new ArrayList<>(trailing(cap, ttm, latestPeriod, annual));
		screening.addAll(fiveYears(cap, ttm, annual));
		// 사업연도와 올해 누계의 연결·별도가 다르면 최근 4분기 합이 없다
		if (!annual.isEmpty() && annual.getFirst().separate() != ttm.separate()) {
			screening.stream().filter(m -> "TTM".equals(m.get("periodType")))
					.forEach(m -> withhold(m, "최근 4분기에 연결과 별도 재무가 섞임", BASIS_MIXED));
		}
		screening.addAll(quarterTrend(quarters, latestPeriod, Scope.of(ttm)));
		return obj("screeningMetrics", screening, "annualMetrics", annualMetrics(cap, annual),
				"annualHistory", annualHistory(annual));
	}

	/**
	 * 연도별 실적(최대 5개 사업연도, 최근 연도부터). 여러 해 지표가 쓴 값 그대로이고 필드 이름은 coreFinancials 행과 같다.
	 * missing: 값이 없는 필드와 사유. 별도 재무는 지배주주 몫을 나누지 않으므로 넣지 않는다
	 */
	static List<Map<String, Object>> annualHistory(List<Fin> annual) {
		return annual.stream().map(f -> {
			Map<String, Object> row = obj("period", f.period(), "periodType", "FY", "consolidation", f.separate() ? "SEPARATE" : "CONSOLIDATED",
					"revenue", f.revenue(), "operatingIncome", f.op(), "netIncome", f.ni().total(), "netIncomeControlling", f.ni().own(),
					"totalEquity", f.equity().total(), "equityControlling", f.equity().own(), "cfo", f.cfo(), "capex", f.capex());
			List<Map<String, Object>> missing = new ArrayList<>();
			row.forEach((field, value) -> {
				Owned owned = field.equals("netIncomeControlling") ? f.ni() : field.equals("equityControlling") ? f.equity() : null;
				if (value == null && !(owned != null && f.separate())) {
					missing.add(obj("field", field, "reasonCode", owned != null && owned.total() != null ? ATTRIBUTION_MISSING : VALUE_MISSING));
				}
			});
			row.put("missing", missing);
			return row;
		}).toList();
	}

	/** annualMetrics: 최근 확정 사업연도. 연간 재무가 없으면 비어 있다 */
	private static List<Map<String, Object>> annualMetrics(long cap, List<Fin> annual) {
		List<Map<String, Object>> annualMetrics = new ArrayList<>();
		if (annual.isEmpty()) {
			return annualMetrics;
		}
		Fin fy = annual.getFirst();
		String p = fy.period();
		Scope whole = Scope.of(fy);
		Fin before = annual.size() > 1 ? annual.get(1) : null;
		annualMetrics.add(m("PER", per(cap, fy.ni().value()), p, "FY", "MULTIPLE", Scope.of(fy, fy.ni().own() != null), "시가총액 ÷ " + p + " 순이익"));
		annualMetrics.add(m("PBR", pbr(cap, fy.equity().value()), p, "FY", "MULTIPLE", Scope.of(fy, fy.equity().own() != null), "시가총액 ÷ " + p + " 기말 자본"));
		// 순이익과 기초·기말 자본이 모두 지배주주 몫일 때만 지배주주, 하나라도 없으면 셋 다 전체로 계산한다
		boolean own = before != null && hasOwn(fy) && before.equity().own() != null;
		Function<Owned, Long> side = own ? Owned::own : Owned::total;
		Long opening = before == null ? null : side.apply(before.equity()), closing = side.apply(fy.equity());
		Long avgEq = opening == null || closing == null ? null : (closing + opening) / 2;
		annualMetrics.add(m("ROE", Calc.ratio(side.apply(fy.ni()), avgEq, "순이익 또는 기초·기말 자본 값 없음", "평균 자본 0 이하"), p, "FY", "RATIO", Scope.of(fy, own),
				"순이익 ÷ 기초·기말 평균 자본"));
		annualMetrics.add(m("ROIC", roic(fy), p, "FY", "RATIO", whole,
				"영업이익 × (1 − 유효세율 " + ratio(taxRate(fy.tax(), fy.pretax())) + ") ÷ (자본총계 + 차입금 − 현금)"));
		annualMetrics.add(m("FCF_YIELD", Calc.ratio(fcf(fy), cap, "영업현금흐름·유형자산 취득 값 없음", null), p, "FY", "RATIO", whole,
				"(영업현금흐름 − 유형·무형자산 취득) ÷ 시가총액"));
		return annualMetrics;
	}

	/** screeningMetrics 중 최근 4분기·최근 분기말 값 */
	private static List<Map<String, Object>> trailing(long cap, Fin ttm, String latestPeriod, List<Fin> annual) {
		List<Map<String, Object>> screening = new ArrayList<>();
		Fin fy = annual.isEmpty() ? null : annual.getFirst();
		String t = ttm.period();
		Scope whole = Scope.of(ttm), income = Scope.of(ttm, ttm.ni().own() != null);
		screening.add(m("PER", per(cap, ttm.ni().value()), t, "TTM", "MULTIPLE", income, "시가총액 ÷ 최근 4분기 순이익"));
		screening.add(m("PBR", pbr(cap, ttm.equity().value()), latestPeriod, "QUARTER", "MULTIPLE", Scope.of(ttm, ttm.equity().own() != null), "시가총액 ÷ " + latestPeriod + " 기말 자본"));
		screening.add(m("ROE", roe(ttm, hasOwn(ttm)), t, "TTM", "RATIO", Scope.of(ttm, hasOwn(ttm)),
				"최근 4분기 순이익 ÷ " + latestPeriod + " 기말 자본"));
		screening.add(m("OPERATING_INCOME", Calc.orMissing(ttm.op(), "영업이익 값 없음"), t, "TTM", "KRW", whole, "최근 4분기 영업이익"));
		screening.add(m("NET_INCOME_TO_OPERATING_INCOME", Calc.ratio(ttm.ni().value(), ttm.op(), "순이익·영업이익 값 없음", "영업이익 0 이하"), t, "TTM", "RATIO", income,
				"최근 4분기 순이익 ÷ 영업이익(크게 웃돌면 일회성 의심)"));
		screening.add(m("TOTAL_EQUITY", Calc.orMissing(ttm.equity().total(), "자본총계 값 없음"), latestPeriod, "QUARTER", "KRW", whole, latestPeriod + " 기말 자본총계"));
		screening.add(m("DEBT_RATIO", debtRatio(ttm), latestPeriod, "QUARTER", "RATIO", whole, "부채총계 ÷ 자본총계"));
		Fin base = annual.stream().filter(f -> !f.period().equals(latestPeriod) && !f.period().equals("FY" + latestPeriod)).findFirst().orElse(null);
		screening.add(m("DEBT_RATIO_CHANGE", difference(debtRatio(ttm), base == null ? Calc.missing("비교할 사업연도 없음") : debtRatio(base)), latestPeriod, "QUARTER", "RATIO",
				whole, "부채비율 − " + (base == null ? "직전 사업연도" : base.period()) + " 기말 부채비율"));
		if (base != null && base.separate() != ttm.separate()) {
			withhold(screening.getLast(), "비교할 두 시점의 연결·별도가 다름", BASIS_MIXED);
		}
		if (fy != null) {
			screening.add(m("INTEREST_COVERAGE", interestCoverage(fy),
					fy.period(), "FY", "MULTIPLE", Scope.of(fy), "영업이익 ÷ 현금흐름표 이자의 지급"));
		}
		return screening;
	}

	/** 여러 해를 쓰는 지표의 연도: 쓸 해와 계약 규칙으로 뺀 해 */
	private record Years(List<Fin> used, List<Map<String, Object>> excluded, boolean controlling) {

		/** 해마다 yearly를 구해 값이 있는 해만 combine으로 합친다. 쓴 연수와 뺀 해를 남긴다. formula의 %s는 쓴 연수 */
		Map<String, Object> metric(String name, Function<Fin, Calc> yearly, Function<List<Double>, Calc> combine, String unit, Scope scope,
				String formula) {
			List<Fin> observed = used.stream().filter(f -> yearly.apply(f).value() != null).toList();
			List<Map<String, Object>> out = new ArrayList<>(excluded);
			used.stream().filter(f -> !observed.contains(f)).forEach(f -> out.add(Metrics.excluded(f, yearly.apply(f).reasonCode())));
			out.sort(Comparator.comparing((Map<String, Object> e) -> (String) e.get("period")).reversed());
			List<Fin> range = observed.isEmpty() ? used : observed;
			Calc calc = observed.isEmpty() ? yearly.apply(used.getFirst())
					: combine.apply(observed.stream().map(f -> yearly.apply(f).value().doubleValue()).toList());
			Map<String, Object> metric = m(name, calc, range.getLast().period() + "~" + range.getFirst().period(), "FY_AVG", unit, scope,
					formula.formatted(observed.size() + "개 연도"));
			metric.put("yearsUsed", observed.size());
			metric.put("excludedYears", out);
			return metric;
		}

		/**
		 * 지배주주 몫이 필요한 지표의 연도. 최근 해를 포함해 세 해 이상에 있으면 있는 해만 지배주주 몫으로, 아니면 모든 해를 전체로 계산한다.
		 * 전체 값으로 채우면 비지배지분이 큰 기업이 실제보다 싸 보인다(결정 기록 54절)
		 */
		Years controlling(Predicate<Fin> hasOwn) {
			List<Fin> own = used.stream().filter(hasOwn).toList();
			if (own.size() < MIN_YEARS || !hasOwn.test(used.getFirst())) {
				return this;
			}
			List<Map<String, Object>> out = new ArrayList<>(used.stream().filter(hasOwn.negate()).map(f -> Metrics.excluded(f, ATTRIBUTION_MISSING)).toList());
			out.addAll(excluded);
			return new Years(own, out, true);
		}
	}

	private static boolean hasOwn(Fin f) {
		return f.ni().own() != null && f.equity().own() != null;
	}

	private static Long fcf(Fin f) {
		return f.cfo() == null || f.capex() == null ? null : f.cfo() - f.capex();
	}

	/** screeningMetrics 중 5개 연도 값: 있는 연도 중 최근 사업연도와 연결·별도가 같은 해만 */
	private static List<Map<String, Object>> fiveYears(long cap, Fin ttm, List<Fin> annual) {
		List<Fin> five = annual.subList(0, Math.min(5, annual.size()));
		if (five.isEmpty()) {
			return List.of();
		}
		Fin latest = five.getFirst();
		Predicate<Fin> sameBasis = f -> f.separate() == latest.separate();
		Years all = new Years(five.stream().filter(sameBasis).toList(),
				five.stream().filter(sameBasis.negate()).map(f -> excluded(f, BASIS_MIXED)).toList(), false);
		Years ni = all.controlling(f -> f.ni().own() != null), both = all.controlling(Metrics::hasOwn);
		Scope whole = Scope.of(latest), niScope = Scope.of(latest, ni.controlling()), bothScope = Scope.of(latest, both.controlling());

		Function<Fin, Calc> income = f -> Calc.orMissing(ni.controlling() ? f.ni().own() : f.ni().total(), "순이익 값 없음");
		Function<Fin, Calc> operating = f -> Calc.orMissing(f.op(), "영업이익 값 없음");
		Function<Fin, Calc> opMargin = f -> margin(f.op(), f.revenue());
		Function<Fin, Calc> roe = f -> roe(f, both.controlling());
		Function<Fin, Calc> free = f -> Calc.orMissing(fcf(f), "영업현금흐름·유형자산 취득 값 없음");
		// 영업현금흐름이 연결 전체라 순이익도 전체로 나눈다
		Function<Fin, Calc> paid = f -> f.ni().total() == null ? Calc.missing("순이익 값 없음") : Calc.orMissing(f.cfo(), "영업현금흐름 값 없음");
		Calc ttmMargin = margin(ttm.op(), ttm.revenue());

		List<Map<String, Object>> metrics = new ArrayList<>();
		metrics.add(ni.metric("PER_NORMALIZED_5Y", income, v -> average(v) <= 0 ? Calc.meaningless("평균 순이익 0 이하") : Calc.of(cap / average(v)),
				"MULTIPLE", niScope, "시가총액 ÷ %s 평균 순이익"));
		metrics.add(all.metric("ROIC_5Y_AVG", Metrics::roic, v -> Calc.of(average(v)), "RATIO", whole, "%s ROIC 평균"));
		metrics.add(all.metric("OPERATING_MARGIN_5Y_AVG", opMargin, v -> Calc.of(average(v)), "RATIO", whole, "%s 영업이익률 평균"));
		metrics.add(all.metric("OPERATING_MARGIN_RANGE_5Y", opMargin, Metrics::spread, "RATIO", whole, "%s 영업이익률 최고 − 최저"));
		Map<String, Object> percentile = all.metric("OPERATING_MARGIN_PERCENTILE_5Y", opMargin, v -> ttmMargin.value() == null ? ttmMargin
				: Calc.of((double) v.stream().filter(x -> x <= ttmMargin.value().doubleValue()).count() / v.size()), "RATIO", whole,
				"최근 4분기 영업이익률 이하인 연간 영업이익률의 비율(%s)");
		percentile.put("period", ttm.period());
		percentile.put("periodType", "TTM");
		metrics.add(percentile);
		metrics.add(both.metric("ROE_5Y_AVG", roe, v -> Calc.of(average(v)), "RATIO", bothScope, "%s 순이익 ÷ 기말 자본 평균"));
		metrics.add(both.metric("ROE_RANGE_5Y", roe, Metrics::spread, "RATIO", bothScope, "%s ROE 최고 − 최저"));
		metrics.add(all.metric("OPERATING_PROFIT_YEARS_5Y", operating, Metrics::positives, "COUNT", whole, "영업이익 흑자 연수(%s)"));
		metrics.add(ni.metric("NET_INCOME_POSITIVE_YEARS_5Y", income, Metrics::positives, "COUNT", niScope, "순이익 흑자 연수(%s)"));
		metrics.add(all.metric("FCF_POSITIVE_YEARS_5Y", free, Metrics::positives, "COUNT", whole, "영업현금흐름 − 유형·무형자산 취득 흑자 연수(%s)"));
		long niSum = all.used().stream().filter(f -> paid.apply(f).value() != null).mapToLong(f -> f.ni().total()).sum();
		metrics.add(all.metric("CFO_TO_NET_INCOME_5Y", paid, v -> niSum <= 0 ? Calc.meaningless("순이익 합 0 이하")
				: Calc.of(v.stream().mapToDouble(Double::doubleValue).sum() / niSum), "RATIO", whole, "%s 영업현금흐름 합 ÷ 전체 순이익 합"));
		if (all.used().size() < MIN_YEARS) {
			metrics.forEach(m -> withhold(m, "연결·별도가 같은 재무가 " + MIN_YEARS + "개 연도보다 적음", INSUFFICIENT_YEARS));
		}

		metrics.addFirst(m("ANNUAL_YEARS", Calc.of((long) five.size()), five.getLast().period() + "~" + latest.period(), "FY", "COUNT", whole,
				"연간 재무가 있는 사업연도 수(최대 5)"));
		metrics.getFirst().put("attribution", null); // 개수라 귀속이 없다
		metrics.add(cfoNegativeLast2(annual));
		return metrics;
	}

	/** 최근 두 사업연도의 영업현금흐름이 같은 기준으로 모두 있을 때만 적자 연수를 낸다. 값이 없는 해를 흑자로 세지 않는다 */
	private static Map<String, Object> cfoNegativeLast2(List<Fin> annual) {
		Fin latest = annual.getFirst();
		String before = "FY" + (Integer.parseInt(latest.period().substring(2)) - 1);
		Fin prior = annual.stream().filter(f -> f.period().equals(before)).findFirst().orElse(null);
		boolean mixed = prior != null && prior.separate() != latest.separate();
		List<Map<String, Object>> excluded = new ArrayList<>();
		if (latest.cfo() == null) {
			excluded.add(excluded(latest, VALUE_MISSING));
		}
		if (mixed) {
			excluded.add(excluded(prior, BASIS_MIXED));
		} else if (prior == null || prior.cfo() == null) {
			excluded.add(obj("period", before, "reasonCode", VALUE_MISSING));
		}
		Calc calc = mixed ? new Calc(null, "최근 두 해의 연결·별도가 다름", BASIS_MIXED)
				: !excluded.isEmpty() ? new Calc(null, "최근 두 해 중 영업현금흐름이 없는 해가 있음", INSUFFICIENT_YEARS)
				: Calc.of(List.of(latest, prior).stream().filter(f -> f.cfo() < 0).count());
		Map<String, Object> metric = m("CFO_NEGATIVE_LAST2", calc, latest.period(), "FY_AVG", "COUNT", Scope.of(latest),
				"최근 2개 사업연도 중 영업현금흐름 적자 연수");
		metric.put("yearsUsed", 2 - excluded.size());
		metric.put("excludedYears", excluded);
		return metric;
	}

	private static double average(List<Double> v) {
		return v.stream().mapToDouble(Double::doubleValue).average().orElseThrow();
	}

	private static Calc spread(List<Double> v) {
		return v.size() < 2 ? new Calc(null, "두 해 이상 값 필요", INSUFFICIENT_YEARS) : Calc.of(Collections.max(v) - Collections.min(v));
	}

	private static Calc positives(List<Double> v) {
		return Calc.of(v.stream().filter(x -> x > 0).count());
	}

	/** screeningMetrics 중 실적 개선: 분기 단독, 전년 동기 대비 */
	private static List<Map<String, Object>> quarterTrend(List<Quarter> quarters, String latestPeriod, Scope basis) {
		List<Map<String, Object>> screening = new ArrayList<>();
		Quarter last = quarters.isEmpty() ? null : quarters.getFirst();
		String qp = last == null ? latestPeriod : last.period();
		Calc none = Calc.missing("분기 단독 값 없음");
		screening.add(m("OPERATING_MARGIN_CHANGE_YOY", last == null ? none : difference(margin(last.now().op(), last.now().revenue()),
				margin(last.prior().op(), last.prior().revenue())), qp, "QUARTER", "RATIO", basis, "분기 영업이익률 − 전년 동기 영업이익률"));
		screening.add(m("REVENUE_GROWTH_YOY", last == null ? none : difference(Calc.ratio(last.now().revenue(), last.prior().revenue(),
				none.reason(), "전년 동기 매출 0 이하"), Calc.of(1)), qp, "QUARTER", "RATIO", basis, "분기 매출 ÷ 전년 동기 매출 − 1"));
		List<Quarter> four = quarters.subList(0, Math.min(4, quarters.size()));
		boolean full = four.size() == 4 && four.stream().allMatch(q -> q.now().op() != null && q.prior().op() != null);
		Calc notFull = Calc.missing("최근 4분기 단독 값이 모두 있어야 함");
		String qRange = four.isEmpty() ? null : four.getLast().period() + "~" + four.getFirst().period();
		screening.add(m("IMPROVED_QUARTERS_4Q", full ? Calc.of(four.stream().filter(q -> q.now().op() > q.prior().op()).count()) : notFull, qRange,
				"QUARTER", "COUNT", basis, "최근 4분기 중 영업이익이 전년 동기보다 늘어난 분기 수"));
		screening.add(m("DECLINED_QUARTERS_4Q", full ? Calc.of(four.stream().filter(q -> q.now().op() < q.prior().op()).count()) : notFull, qRange,
				"QUARTER", "COUNT", basis, "최근 4분기 중 영업이익이 전년 동기보다 줄어든 분기 수"));
		screening.add(m("PROFITABLE_QUARTERS_4Q", full ? Calc.of(four.stream().filter(q -> q.now().op() > 0).count()) : notFull, qRange,
				"QUARTER", "COUNT", basis, "최근 4분기 중 영업이익 흑자 분기 수"));
		String reason = "4분기 단독을 만드는 두 보고서의 연결·별도가 다름";
		if (last != null && last.mixed()) {
			screening.subList(0, 2).forEach(m -> withhold(m, reason, BASIS_MIXED));
		}
		if (four.stream().anyMatch(Quarter::mixed)) {
			screening.subList(2, 5).forEach(m -> withhold(m, reason, BASIS_MIXED));
		}
		return screening;
	}
}
