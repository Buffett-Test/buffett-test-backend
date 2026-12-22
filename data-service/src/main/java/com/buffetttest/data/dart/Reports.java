package com.buffetttest.data.dart;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 공시 목록에서 정기보고서 기간을 고른다. ponytail: 12월 결산 기업만 (다른 결산월은 예외) */
public final class Reports {

	public record Period(int year, int month) implements Comparable<Period> {
		public int compareTo(Period o) {
			return Integer.compare(year * 100 + month, o.year * 100 + o.month);
		}

		@Override
		public String toString() {
			return year + "." + (month < 10 ? "0" : "") + month;
		}

		public String reprtCode() {
			return switch (month) {
				case 3 -> "11013";
				case 6 -> "11012";
				case 9 -> "11014";
				default -> "11011";
			};
		}

		/** 보고기간 말 (yyyy-MM-dd) */
		String end() {
			return year + "-" + (month == 3 ? "03-31" : month == 6 ? "06-30" : month == 9 ? "09-30" : "12-31");
		}
	}

	public record Report(String rceptNo, String name, String rceptDt) {}

	private static final Pattern NAME = Pattern.compile("(사업|반기|분기)보고서 \\((\\d{4})\\.(\\d{2})\\)");

	private Reports() {}

	/** 기준일(YYYYMMDD)까지 제출된 정기보고서: 기간별 최신 정정본 */
	public static TreeMap<Period, Report> periods(List<Map<String, String>> rows, String baseDate) {
		TreeMap<Period, Report> got = new TreeMap<>();
		for (Map<String, String> r : rows) {
			Matcher m = NAME.matcher(r.get("report_nm"));
			// [첨부정정]은 첨부서류만 고친 공시라 본문(document.xml)이 없다(014). 원래 보고서를 쓴다. [첨부추가]는 본문이 있어 그대로 쓴다
			if (!m.find() || r.get("rcept_dt").compareTo(baseDate) > 0 || r.get("report_nm").contains("[첨부정정]")) {
				continue;
			}
			int month = Integer.parseInt(m.group(3));
			boolean decemberFy = m.group(1).equals("사업") ? month == 12
					: m.group(1).equals("반기") ? month == 6 : month == 3 || month == 9;
			if (!decemberFy) {
				throw new IllegalArgumentException("12월 결산이 아닌 기업: " + r.get("report_nm"));
			}
			Period p = new Period(Integer.parseInt(m.group(2)), month);
			Report old = got.get(p);
			if (old == null || r.get("rcept_no").compareTo(old.rceptNo()) > 0) {
				got.put(p, new Report(r.get("rcept_no"), r.get("report_nm").strip(), r.get("rcept_dt")));
			}
		}
		return got;
	}

	/** 평가에 쓰는 기간: 최신, 최신 사업보고서, 최신 반기·사업보고서(⑪⑮), 직전 기간(⑦ 비교). 없으면 null */
	public record Picked(Period latest, Period annual, Period holding, Period previous) {}

	public static Picked pick(TreeMap<Period, Report> got) {
		if (got.isEmpty()) {
			return null;
		}
		Period latest = got.lastKey();
		Period annual = got.descendingKeySet().stream().filter(p -> p.month() == 12).findFirst().orElse(null);
		Period holding = got.descendingKeySet().stream().filter(p -> p.month() % 6 == 0).findFirst().orElse(null);
		return annual == null ? null : new Picked(latest, annual, holding, got.lowerKey(latest));
	}
}
