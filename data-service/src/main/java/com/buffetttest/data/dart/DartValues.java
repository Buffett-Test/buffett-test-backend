package com.buffetttest.data.dart;

import java.math.BigDecimal;

/** OpenDART 응답 칸의 글자를 값으로 */
final class DartValues {

	private DartValues() {}

	/** "1,083" → 1083. 정수가 아니면 null */
	static Long num(String s) {
		if (s == null) {
			return null;
		}
		String t = s.replace(",", "").strip();
		return t.matches("-?\\d+") ? Long.valueOf(t) : null;
	}

	/** "8.51" → 0.0851. 숫자가 아니면 null */
	static BigDecimal pct(String s) {
		String t = s == null ? "" : s.replace(",", "").replace("%", "").strip();
		return t.matches("-?\\d+(\\.\\d+)?") ? new BigDecimal(t).movePointLeft(2).stripTrailingZeros() : null;
	}

	/** 공백을 하나로. 비었거나 "-"면 null */
	static String one(String s) {
		String t = s == null ? "" : s.replaceAll("\\s+", " ").strip();
		return t.isEmpty() || t.equals("-") ? null : t;
	}

	/** one과 같고, "해당사항 없음"도 null */
	static String none(String s) {
		String t = one(s);
		return t == null || t.matches("해당\\s*사항\\s*없음|없음|해당없음") ? null : t;
	}
}
