package com.buffetttest.data.dart;

import static com.buffetttest.data.JsonDoc.obj;

import java.util.List;
import java.util.Map;

/** 마감 후 정정본 거르기 */
final class Corrections {

	private Corrections() {}

	/**
	 * 응답 행 중 접수일이 기준일 뒤인 것(마감 후 정정본)이 있으면 그 응답을 쓰지 않는다.
	 * OpenDART는 정정 전 값을 주지 않으므로 응답 전체를 빼고 issues에 남긴다
	 */
	static List<Map<String, String>> beforeDeadline(List<Map<String, String>> rows, String baseDate, String label,
			List<Map<String, Object>> issues) {
		String late = rows.stream().map(r -> r.getOrDefault("rcept_no", "")).filter(r -> r.length() >= 8 && r.substring(0, 8).compareTo(baseDate) > 0)
				.max(String::compareTo).orElse(null);
		if (late == null) {
			return rows;
		}
		issues.add(obj("code", "POST_DEADLINE_CORRECTION", "data", label, "rceptNo", late,
				"message", "기준일 뒤 정정본 값이라 이번 스냅샷에서 뺌. 다음 배치에 반영"));
		return List.of();
	}
}
