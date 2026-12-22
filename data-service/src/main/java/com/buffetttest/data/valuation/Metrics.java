package com.buffetttest.data.valuation;

import static com.buffetttest.data.JsonDoc.obj;
import static com.buffetttest.data.krx.PriceHistory.ratio;

import java.util.ArrayList;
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

	private static final String BASIS_MIXED = "BASIS_MIXED", INSUFFICIENT_YEARS = "INSUFFICIENT_YEARS", ATTRIBUTION_MISSING = "ATTRIBUTION_MISSING";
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

	private static Map<String, Object> m(String name, Object value, String period, String type, String unit, Scope scope,
			String formula, String reason) {
		Map<String, Object> out = obj("name", name, "value", value instanceof Double v ? ratio(v) : value, "period", period,
				"periodType", type, "unit", unit, "scope", scope.text(), "attribution", scope.attribution(), "formula", formula);
		if (value == null) {
			out.put("reason", reason);
		}
		return out;
	}

	private static Double div(Long a, Long b) {
		return a == null || b == null || b == 0 ? null : (double) a / b;
	}

	/** 계약 규칙 때문에 값을 내지 않는 지표. 사유와 코드를 남긴다 */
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

	private static Double roic(Fin f) {
		Long ic = investedCapital(f);
		return f.op() == null || ic == null || ic <= 0 ? null : f.op() * (1 - taxRate(f.tax(), f.pretax())) / ic;
	}

	private static Double margin(Long op, Long revenue) {
		return revenue == null || revenue <= 0 ? null : div(op, revenue);
	}

	/** PER: 순이익 적자·값 없음은 null */
	private static Map<String, Object> per(long cap, Long ni, String period, String type, Scope scope, String formula) {
		String reason = ni == null ? "순이익 값 없음" : ni <= 0 ? "순이익 적자(" + ni + "원)" : null;
		return m("PER", reason == null ? (double) cap / ni : null, period, type, "MULTIPLE", scope, formula, reason);
	}

	private static Map<String, Object> pbr(long cap, Long eq, String period, String type, Scope scope, String formula) {
		String reason = eq == null ? "자본 값 없음" : eq <= 0 ? "자본잠식(" + eq + "원)" : null;
		return m("PBR", reason == null ? (double) cap / eq : null, period, type, "MULTIPLE", scope, formula, reason);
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
		return obj("screeningMetrics", screening, "annualMetrics", annualMetrics(cap, annual));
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
		annualMetrics.add(per(cap, fy.ni().value(), p, "FY", Scope.of(fy, fy.ni().own() != null), "시가총액 ÷ " + p + " 순이익"));
		annualMetrics.add(pbr(cap, fy.equity().value(), p, "FY", Scope.of(fy, fy.equity().own() != null), "시가총액 ÷ " + p + " 기말 자본"));
		// 순이익과 기초·기말 자본이 모두 지배주주 몫일 때만 지배주주, 하나라도 없으면 셋 다 전체로 계산한다
		boolean own = before != null && hasOwn(fy) && before.equity().own() != null;
		Function<Owned, Long> side = own ? Owned::own : Owned::total;
		Long opening = before == null ? null : side.apply(before.equity()), closing = side.apply(fy.equity());
		Long avgEq = opening == null || closing == null ? null : (closing + opening) / 2;
		annualMetrics.add(m("ROE", avgEq == null || avgEq <= 0 ? null : div(side.apply(fy.ni()), avgEq), p, "FY", "RATIO", Scope.of(fy, own),
				"순이익 ÷ 기초·기말 평균 자본", avgEq == null ? "기초 자본 값 없음" : "평균 자본 0 이하 또는 순이익 값 없음"));
		annualMetrics.add(m("ROIC", roic(fy), p, "FY", "RATIO", whole,
				"영업이익 × (1 − 유효세율 " + ratio(taxRate(fy.tax(), fy.pretax())) + ") ÷ (자본총계 + 차입금 − 현금)", "영업이익·투하자본 값 없음 또는 투하자본 0 이하"));
		Long fcf = fy.cfo() == null || fy.capex() == null ? null : fy.cfo() - fy.capex();
		annualMetrics.add(m("FCF_YIELD", fcf == null ? null : (double) fcf / cap, p, "FY", "RATIO", whole,
				"(영업현금흐름 − 유형·무형자산 취득) ÷ 시가총액", "영업현금흐름·유형자산 취득 값 없음"));
		return annualMetrics;
	}

	/** screeningMetrics 중 최근 4분기·최근 분기말 값 */
	private static List<Map<String, Object>> trailing(long cap, Fin ttm, String latestPeriod, List<Fin> annual) {
		List<Map<String, Object>> screening = new ArrayList<>();
		Fin fy = annual.isEmpty() ? null : annual.getFirst();
		String t = ttm.period();
		Scope whole = Scope.of(ttm), income = Scope.of(ttm, ttm.ni().own() != null);
		screening.add(per(cap, ttm.ni().value(), t, "TTM", income, "시가총액 ÷ 최근 4분기 순이익"));
		screening.add(pbr(cap, ttm.equity().value(), latestPeriod, "QUARTER", Scope.of(ttm, ttm.equity().own() != null), "시가총액 ÷ " + latestPeriod + " 기말 자본"));
		screening.add(m("ROE", roe(ttm, hasOwn(ttm)), t, "TTM", "RATIO", Scope.of(ttm, hasOwn(ttm)),
				"최근 4분기 순이익 ÷ " + latestPeriod + " 기말 자본", "자본잠식 또는 값 없음"));
		screening.add(m("OPERATING_INCOME", ttm.op(), t, "TTM", "KRW", whole, "최근 4분기 영업이익", "영업이익 값 없음"));
		screening.add(m("NET_INCOME_TO_OPERATING_INCOME", ttm.op() == null || ttm.op() <= 0 ? null : div(ttm.ni().value(), ttm.op()), t, "TTM", "RATIO", income,
				"최근 4분기 순이익 ÷ 영업이익(크게 웃돌면 일회성 의심)", "영업이익 적자 또는 값 없음"));
		screening.add(m("TOTAL_EQUITY", ttm.equity().total(), latestPeriod, "QUARTER", "KRW", whole, latestPeriod + " 기말 자본총계", "자본총계 값 없음"));
		screening.add(m("DEBT_RATIO", debtRatio(ttm), latestPeriod, "QUARTER", "RATIO", whole, "부채총계 ÷ 자본총계", "자본잠식 또는 값 없음"));
		Fin base = annual.stream().filter(f -> !f.period().equals(latestPeriod) && !f.period().equals("FY" + latestPeriod)).findFirst().orElse(null);
		Double nowRatio = debtRatio(ttm), baseRatio = base == null ? null : debtRatio(base);
		screening.add(m("DEBT_RATIO_CHANGE", nowRatio == null || baseRatio == null ? null : nowRatio - baseRatio, latestPeriod, "QUARTER", "RATIO",
				whole, "부채비율 − " + (base == null ? "직전 사업연도" : base.period()) + " 기말 부채비율", "비교할 부채비율 없음"));
		if (base != null && base.separate() != ttm.separate()) {
			withhold(screening.getLast(), "비교할 두 시점의 연결·별도가 다름", BASIS_MIXED);
		}
		if (fy != null) {
			screening.add(m("INTEREST_COVERAGE", fy.interestPaid() == null || fy.interestPaid() == 0 ? null : div(fy.op(), Math.abs(fy.interestPaid())),
					fy.period(), "FY", "MULTIPLE", Scope.of(fy), "영업이익 ÷ 현금흐름표 이자의 지급", "이자 지급 없음 또는 값 없음"));
		}
		return screening;
	}

	/** 여러 해를 쓰는 지표의 연도: 쓴 해와 뺀 해 */
	private record Years(List<Fin> used, List<Map<String, Object>> excluded, boolean controlling) {

		String range() {
			return used.isEmpty() ? null : used.getLast().period() + "~" + used.getFirst().period();
		}

		String label() {
			return used.size() + "개 연도";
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

	/** 순이익 ÷ 기말 자본. 순이익과 자본의 귀속을 맞춘다 */
	private static Double roe(Fin f, boolean controlling) {
		Long equity = controlling ? f.equity().own() : f.equity().total();
		return equity == null || equity <= 0 ? null : div(controlling ? f.ni().own() : f.ni().total(), equity);
	}

	private static Double debtRatio(Fin f) {
		Long equity = f.equity().total();
		return equity == null || equity <= 0 ? null : div(f.liabilities(), equity);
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
		Scope whole = Scope.of(latest);

		List<Map<String, Object>> metrics = new ArrayList<>();
		String range = all.range(), years = all.label();
		Years ni = all.controlling(f -> f.ni().own() != null);
		Function<Fin, Long> income = f -> ni.controlling() ? f.ni().own() : f.ni().total();
		Double avgNi = avg(ni.used(), f -> income.apply(f) == null ? null : (double) income.apply(f));
		metrics.add(with(ni, m("PER_NORMALIZED_5Y", avgNi == null || avgNi <= 0 ? null : cap / avgNi, ni.range(), "FY_AVG", "MULTIPLE",
				Scope.of(latest, ni.controlling()), "시가총액 ÷ " + ni.label() + " 평균 순이익", "평균 순이익 적자 또는 값 없음")));
		metrics.add(with(all, m("ROIC_5Y_AVG", avg(all.used(), Metrics::roic), range, "FY_AVG", "RATIO", whole, years + " ROIC 평균", "ROIC 값 없음")));
		Function<Fin, Double> opMargin = f -> margin(f.op(), f.revenue());
		metrics.add(with(all, m("OPERATING_MARGIN_5Y_AVG", avg(all.used(), opMargin), range, "FY_AVG", "RATIO", whole, years + " 영업이익률 평균",
				"매출·영업이익 값 없음")));
		metrics.add(with(all, m("OPERATING_MARGIN_RANGE_5Y", spread(all.used(), opMargin), range, "FY_AVG", "RATIO", whole,
				years + " 영업이익률 최고 − 최저", "두 해 이상 값 필요")));
		Double ttmMargin = margin(ttm.op(), ttm.revenue());
		List<Double> margins = all.used().stream().map(opMargin).filter(v -> v != null).toList();
		metrics.add(with(all, m("OPERATING_MARGIN_PERCENTILE_5Y", ttmMargin == null || margins.isEmpty() ? null
				: (double) margins.stream().filter(v -> v <= ttmMargin).count() / margins.size(), ttm.period(), "TTM", "RATIO", whole,
				"최근 4분기 영업이익률 이하인 연간 영업이익률의 비율(" + years + ")", "영업이익률 값 없음")));
		Years both = all.controlling(Metrics::hasOwn);
		Scope bothScope = Scope.of(latest, both.controlling());
		Function<Fin, Double> roe = f -> roe(f, both.controlling());
		metrics.add(with(both, m("ROE_5Y_AVG", avg(both.used(), roe), both.range(), "FY_AVG", "RATIO", bothScope,
				both.label() + " 순이익 ÷ 기말 자본 평균", "ROE 값 없음")));
		metrics.add(with(both, m("ROE_RANGE_5Y", spread(both.used(), roe), both.range(), "FY_AVG", "RATIO", bothScope,
				both.label() + " ROE 최고 − 최저", "두 해 이상 값 필요")));
		metrics.add(with(all, count("OPERATING_PROFIT_YEARS_5Y", all.used(), f -> f.op() != null && f.op() > 0, range, whole,
				"영업이익 흑자 연수(" + years + ")")));
		metrics.add(with(ni, count("NET_INCOME_POSITIVE_YEARS_5Y", ni.used(), f -> income.apply(f) != null && income.apply(f) > 0, ni.range(),
				Scope.of(latest, ni.controlling()), "순이익 흑자 연수(" + ni.label() + ")")));
		metrics.add(with(all, count("FCF_POSITIVE_YEARS_5Y", all.used(), f -> f.cfo() != null && f.capex() != null && f.cfo() - f.capex() > 0, range,
				whole, "영업현금흐름 − 유형·무형자산 취득 흑자 연수(" + years + ")")));
		// 영업현금흐름이 연결 전체라 순이익도 전체로 나눈다
		List<Fin> paid = all.used().stream().filter(f -> f.cfo() != null && f.ni().total() != null).toList();
		long cfoSum = paid.stream().mapToLong(Fin::cfo).sum(), niSum = paid.stream().mapToLong(f -> f.ni().total()).sum();
		metrics.add(with(all, m("CFO_TO_NET_INCOME_5Y", niSum <= 0 ? null : (double) cfoSum / niSum, range, "FY_AVG", "RATIO", whole,
				years + " 영업현금흐름 합 ÷ 전체 순이익 합", "순이익 합 0 이하 또는 값 없음")));
		if (all.used().size() < MIN_YEARS) {
			metrics.forEach(m -> withhold(m, "연결·별도가 같은 재무가 " + MIN_YEARS + "개 연도보다 적음", INSUFFICIENT_YEARS));
		}

		metrics.addFirst(m("ANNUAL_YEARS", (long) five.size(), five.getLast().period() + "~" + latest.period(), "FY", "COUNT", whole,
				"연간 재무가 있는 사업연도 수(최대 5)", null));
		metrics.getFirst().put("attribution", null); // 개수라 귀속이 없다
		List<Fin> last2 = five.subList(0, Math.min(2, five.size()));
		metrics.add(count("CFO_NEGATIVE_LAST2", last2, f -> f.cfo() != null && f.cfo() < 0, latest.period(), whole,
				"최근 2개 사업연도 중 영업현금흐름 적자 연수"));
		if (!last2.stream().allMatch(sameBasis)) {
			withhold(metrics.getLast(), "최근 두 해의 연결·별도가 다름", BASIS_MIXED);
		}
		return metrics;
	}

	private static Map<String, Object> with(Years years, Map<String, Object> metric) {
		metric.put("excludedYears", years.excluded());
		return metric;
	}

	/** screeningMetrics 중 실적 개선: 분기 단독, 전년 동기 대비 */
	private static List<Map<String, Object>> quarterTrend(List<Quarter> quarters, String latestPeriod, Scope basis) {
		List<Map<String, Object>> screening = new ArrayList<>();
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
		String reason = "4분기 단독을 만드는 두 보고서의 연결·별도가 다름";
		if (last != null && last.mixed()) {
			screening.subList(0, 2).forEach(m -> withhold(m, reason, BASIS_MIXED));
		}
		if (four.stream().anyMatch(Quarter::mixed)) {
			screening.subList(2, 5).forEach(m -> withhold(m, reason, BASIS_MIXED));
		}
		return screening;
	}

	private static Map<String, Object> count(String name, List<Fin> fs, Predicate<Fin> p, String period, Scope scope, String formula) {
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
