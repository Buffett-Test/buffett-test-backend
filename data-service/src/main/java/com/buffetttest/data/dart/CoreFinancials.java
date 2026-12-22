package com.buffetttest.data.dart;

import static com.buffetttest.data.JsonDoc.obj;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.buffetttest.data.dart.Reports.Period;

/** ① 핵심 재무. make_sample.py의 규칙을 옮겼다. 금액은 원 단위 정수 */
final class CoreFinancials {

	private CoreFinancials() {}

	/** 한 기간 행. is·bs·cf는 각 재무제표 묶음에서 읽을 필드 이름(없으면 그 묶음은 null) */
	private static Map<String, Object> row(String period, String type, Statement st, String is, String bs, String cf) {
		Function<Account, Long> f = a -> {
			String field = a.sj() == Account.BS ? bs : a.sj() == Account.CF ? cf : is;
			return field == null ? null : st.pick(a, field);
		};
		Long capex = cf == null ? null : st.capex(cf);
		Map<String, Object> row = obj("period", period, "periodType", type, "consolidation", null,
				"revenue", f.apply(Account.REVENUE), "operatingIncome", f.apply(Account.OP),
				"netIncome", f.apply(Account.NI), "netIncomeControlling", f.apply(Account.NI_OWN),
				"totalAssets", f.apply(Account.ASSETS), "totalLiabilities", f.apply(Account.DEBT),
				"totalEquity", f.apply(Account.EQ), "equityControlling", f.apply(Account.EQ_OWN),
				"cfo", f.apply(Account.CFO), "cfi", f.apply(Account.CFI), "cff", f.apply(Account.CFF),
				"capex", capex,
				"cash", f.apply(Account.CASH), "borrowings", bs == null ? null : st.borrowings(bs));
		// 워커는 기간만 있는 행을 값 없는 행으로 고른다. 재무가 없으면 연결·별도도 비운다
		if (row.entrySet().stream().anyMatch(e -> !e.getKey().startsWith("period") && e.getValue() != null)) {
			row.put("consolidation", st.separate() ? "SEPARATE" : "CONSOLIDATED");
		}
		return row;
	}

	/**
	 * 기간별 행. 사업보고서가 최신이면 최근 3개 사업연도. 분기·반기가 최신이면 올해 누계, 최근 분기 단독, 전년 동기 누계, 최근 2개 사업연도.
	 * 분기 보고서의 손익 thstrm_amount는 석 달, thstrm_add_amount는 누계. 현금흐름 thstrm_amount는 누계라 단독 값은 직전 분기 누계를 뺀다.
	 */
	static List<Map<String, Object>> rows(Period latest, Statement q, Statement annual,
			Statement prevQuarter) {
		int y = latest.year();
		List<Map<String, Object>> rows = new ArrayList<>();
		if (latest.month() == 12) {
			rows.add(row("FY" + y, "FY", annual, "thstrm_amount", "thstrm_amount", "thstrm_amount"));
			rows.add(row("FY" + (y - 1), "FY", annual, "frmtrm_amount", "frmtrm_amount", "frmtrm_amount"));
			rows.add(row("FY" + (y - 2), "FY", annual, "bfefrmtrm_amount", "bfefrmtrm_amount", "bfefrmtrm_amount"));
			return rows;
		}
		String quarter = "Q" + latest.month() / 3;
		// 1분기는 누계가 곧 단독. 일부 회사는 1분기 누계 필드를 비워 둔다
		String cumIs = latest.month() == 3 ? "thstrm_amount" : "thstrm_add_amount";
		rows.add(row(y + quarter, "CUMULATIVE", q, cumIs, "thstrm_amount", "thstrm_amount"));
		if (latest.month() > 3) {
			Map<String, Object> single = row(y + quarter, "QUARTER", q, "thstrm_amount", null, null);
			for (var e : Map.of("cfo", Account.CFO, "cfi", Account.CFI, "cff", Account.CFF).entrySet()) {
				Long cum = q.pick(e.getValue(), "thstrm_amount"), before = prevQuarter.pick(e.getValue(), "thstrm_amount");
				single.put(e.getKey(), cum == null || before == null ? null : cum - before);
			}
			Long cum = q.capex("thstrm_amount"), before = prevQuarter.capex("thstrm_amount");
			single.put("capex", cum == null || before == null ? null : cum - before);
			rows.add(single);
		}
		rows.add(row((y - 1) + quarter, "CUMULATIVE", q, "frmtrm_add_amount", null, "frmtrm_amount"));
		rows.add(row("FY" + (y - 1), "FY", annual, "thstrm_amount", "thstrm_amount", "thstrm_amount"));
		rows.add(row("FY" + (y - 2), "FY", annual, "frmtrm_amount", "frmtrm_amount", "frmtrm_amount"));
		return rows;
	}
}
