package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.DartValues.one;
import static com.buffetttest.data.dart.DartValues.pct;
import static com.buffetttest.data.JsonDoc.obj;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** ⑫ 지배구조 신호. 대주주 거래는 원문에서 채운다 */
final class Governance {

	private Governance() {}

	/** status 000이어도 key 값이 모두 "-"인 표(분기보고서에서 기재를 생략한 경우). 결정 기록 16절: 이때는 직전 보고서 값을 쓴다 */
	static boolean blank(List<Map<String, String>> rows, String key) {
		return rows.stream().allMatch(r -> one(r.get(key)) == null);
	}

	/** hyslrSttus: 보통주(의결권 있는 주식) 기준 최대주주 본인과 특수관계인 합계(계) */
	static Map<String, Object> largestHolder(List<Map<String, String>> rows) {
		Map<String, String> self = null, total = null;
		for (Map<String, String> r : rows) {
			String kind = one(r.get("stock_knd"));
			// "보통주", "의결권 있는 주식"(SK하이닉스), "의결권 있는 보통주". "의결권 없는 …"·우선주는 제외
			if (kind == null || !(kind.equals("보통주") || kind.startsWith("의결권 있는"))) {
				continue;
			}
			String nm = one(r.get("nm")), relate = r.getOrDefault("relate", "");
			if ("계".equals(nm)) {
				total = r;
			} else if (self == null && relate.matches(".*(최대주주\\s*본인|^본인|本人|^최대주주$).*")) {
				self = r;
			}
		}
		if (self == null) {
			return null;
		}
		return obj("name", one(self.get("nm")), "ratio", pct(self.get("trmend_posesn_stock_qota_rt")),
				"ratioWithRelated", total == null ? null : pct(total.get("trmend_posesn_stock_qota_rt")));
	}

	/** hyslrChgSttus: since(YYYYMMDD) 이후 최대주주 변동 */
	static List<Map<String, Object>> changes(List<Map<String, String>> rows, String since) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map<String, String> r : rows) {
			String day = r.getOrDefault("change_on", "").replaceAll("\\D", "");
			if (day.length() == 8 && day.compareTo(since) >= 0) {
				out.add(obj("date", day.substring(0, 4) + "-" + day.substring(4, 6) + "-" + day.substring(6),
						"holder", one(r.get("mxmm_shrholdr_nm")), "ratio", pct(r.get("qota_rt")), "cause", one(r.get("change_cause"))));
			}
		}
		return out;
	}
}
