package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.DartValues.num;
import static com.buffetttest.data.dart.DartValues.one;
import static com.buffetttest.data.dart.DartValues.pct;
import static com.buffetttest.data.JsonDoc.obj;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import com.buffetttest.data.dart.Reports.Period;

/** ③ 주주환원·자금조달. 금액은 원 단위 정수, 비율은 소수. 미상환 CB·BW는 원문에서 채운다 */
final class ShareholderReturns {

	private ShareholderReturns() {}

	/** alotMatter: 보통주 주당 현금배당금(원), 현금배당금총액(백만원 → 원), 배당성향·수익률(% → 소수) */
	static List<Map<String, Object>> dividends(Period latest, List<Map<String, String>> rows) {
		String now = latest.month() == 12 ? "" + latest.year() : latest.year() + "Q" + latest.month() / 3;
		String[][] cols = {{"thstrm", now}, {"frmtrm", "" + (latest.year() - 1)}, {"lwfr", "" + (latest.year() - 2)}};
		List<Map<String, Object>> out = new ArrayList<>();
		for (String[] c : cols) {
			Long perShare = null, total = null;
			BigDecimal payout = null, yield = null;
			for (Map<String, String> r : rows) {
				String se = r.getOrDefault("se", "").replace(" ", ""), v = r.get(c[0]);
				boolean common = !"우선주".equals(r.get("stock_knd"));
				if (se.startsWith("주당현금배당금") && common && perShare == null) {
					perShare = num(v);
				} else if (se.startsWith("현금배당금총액")) {
					Long m = num(v);
					total = m == null ? null : m * (se.contains("백만원") ? 1_000_000 : 1);
				} else if (se.contains("현금배당성향") && payout == null) {
					payout = pct(v);
				} else if (se.startsWith("현금배당수익률") && common && yield == null) {
					yield = pct(v);
				}
			}
			out.add(obj("period", c[1], "periodType", c[0].equals("thstrm") && latest.month() != 12 ? "CUMULATIVE" : "FY",
					"perShare", perShare, "total", total, "payoutRatio", payout, "yield", yield));
		}
		return out;
	}

	/** irdsSttus: since(YYYYMMDD) 이후 증자·감자 */
	static List<Map<String, Object>> capitalChanges(List<Map<String, String>> rows, String since) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map<String, String> r : rows) {
			String day = r.getOrDefault("isu_dcrs_de", "").replaceAll("\\D", "");
			if (day.length() == 8 && day.compareTo(since) >= 0) {
				out.add(obj("date", day.substring(0, 4) + "-" + day.substring(4, 6) + "-" + day.substring(6),
						"type", one(r.get("isu_dcrs_stle")), "stockKind", one(r.get("isu_dcrs_stock_knd")),
						"shares", num(r.get("isu_dcrs_qy")), "faceValue", num(r.get("isu_dcrs_mstvdv_fval_amount")),
						"pricePerShare", num(r.get("isu_dcrs_mstvdv_amount"))));
			}
		}
		out.sort(Comparator.comparing((Map<String, Object> m) -> (String) m.get("date")).reversed());
		return out;
	}

	/** cprndNrdmpBlce 합계 행의 회사채 미상환 잔액(원). 응답이 없으면 null, "-"면 0 */
	static Long bondsOutstanding(List<Map<String, String>> rows) {
		return rows.stream().filter(r -> "합계".equals(one(r.get("remndr_exprtn2")))).findFirst()
				.map(r -> {
					Long v = num(r.get("sm"));
					return v == null ? 0L : v;
				}).orElse(null);
	}
}
