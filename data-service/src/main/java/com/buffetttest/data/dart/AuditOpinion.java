package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.DartValues.none;
import static com.buffetttest.data.dart.DartValues.one;
import static com.buffetttest.data.JsonDoc.obj;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** ⑨ 감사의견. 내부회계 의견은 원문에서 채운다 */
final class AuditOpinion {

	private AuditOpinion() {}

	private static final Pattern GOING_CONCERN = Pattern.compile("계속기업.*(불확실|의문)");

	/** 사업보고서의 당기 감사의견. 계속기업 불확실성은 최신·사업보고서의 강조사항·특기사항 문구로 판정 */
	static Map<String, Object> of(List<Map<String, String>> annual, List<Map<String, String>> latest) {
		Map<String, String> cur = annual.stream().filter(r -> r.getOrDefault("bsns_year", "").contains("당기")).findFirst()
				.orElse(annual.isEmpty() ? null : annual.get(0));
		if (cur == null) {
			return null;
		}
		String emphasis = none(cur.get("emphs_matter"));
		List<String> kam = new ArrayList<>();
		String k = none(cur.get("core_adt_matter"));
		if (k != null) {
			for (String line : cur.get("core_adt_matter").split("\\n")) {
				String t = one(line.replaceFirst("^\\s*\\d+[.)]\\s*", ""));
				if (t != null) {
					kam.add(t);
				}
			}
		}
		boolean concern = false;
		for (Map<String, String> r : concat(annual, latest)) {
			concern |= GOING_CONCERN.matcher(r.getOrDefault("emphs_matter", "") + " " + r.getOrDefault("adt_reprt_spcmnt_matter", "")).find();
		}
		String opinion = one(cur.get("adt_opinion"));
		return obj("opinion", opinion == null ? null : opinion.replaceFirst("의견$", ""), "auditor", one(cur.get("adtor")),
				"emphasis", emphasis, "keyAuditMatters", kam, "goingConcern", concern, "internalControlOpinion", null);
	}

	private static <T> List<T> concat(List<T> a, List<T> b) {
		List<T> out = new ArrayList<>(a);
		out.addAll(b);
		return out;
	}
}
