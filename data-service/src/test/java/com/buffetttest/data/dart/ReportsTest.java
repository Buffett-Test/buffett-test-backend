package com.buffetttest.data.dart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.buffetttest.data.dart.Reports.Period;

class ReportsTest {

	private static Map<String, String> r(String name, String no) {
		return Map.of("report_nm", name, "rcept_no", no, "rcept_dt", no.substring(0, 8));
	}

	private static final List<Map<String, String>> ROWS = List.of(
			r("사업보고서 (2025.12)", "20260310000001"),
			r("[기재정정]사업보고서 (2025.12)", "20260401000002"),
			r("분기보고서 (2026.03)", "20260515000003"),
			r("반기보고서 (2026.06)", "20260814000004"),
			r("분기보고서 (2026.09)", "20261114000005"),
			r("주요사항보고서(자기주식취득결정)", "20261120000006"));

	@Test
	void 기준일까지_기간별_최신_정정본() {
		var got = Reports.periods(ROWS, "20261113");
		assertEquals(List.of(new Period(2025, 12), new Period(2026, 3), new Period(2026, 6)), List.copyOf(got.keySet()));
		assertEquals("20260401000002", got.get(new Period(2025, 12)).rceptNo());

		var p = Reports.pick(got);
		assertEquals(new Period(2026, 6), p.latest());
		assertEquals(new Period(2025, 12), p.annual());
		assertEquals(new Period(2026, 6), p.holding());
		assertEquals(new Period(2026, 3), p.previous());
		assertEquals("11012", p.latest().reprtCode());
	}

	@Test
	void 첨부만_고친_정정은_본문이_없으므로_원래_보고서를_쓴다() {
		// 삼성화재 2025 사업보고서: [첨부정정] 접수번호는 document.xml이 014(파일 없음)
		var got = Reports.periods(List.of(
				r("사업보고서 (2025.12)", "20260312001399"),
				r("[첨부정정]사업보고서 (2025.12)", "20260313001226")), "20261204");
		assertEquals("20260312001399", got.get(new Period(2025, 12)).rceptNo());
		// [첨부추가]는 목록에서 원래 보고서를 대신해 혼자 나오고 본문도 있다(코미팜 2025 사업보고서)
		got = Reports.periods(List.of(r("[첨부추가]사업보고서 (2025.12)", "20260318001653")), "20261204");
		assertEquals("20260318001653", got.get(new Period(2025, 12)).rceptNo());
		// 본문을 고친 기재정정은 그대로 최신 정정본
		got = Reports.periods(List.of(
				r("사업보고서 (2025.12)", "20260312001399"),
				r("[첨부정정]사업보고서 (2025.12)", "20260313001226"),
				r("[기재정정]사업보고서 (2025.12)", "20260320000001")), "20261204");
		assertEquals("20260320000001", got.get(new Period(2025, 12)).rceptNo());
	}

	@Test
	void 사업보고서가_없으면_null_12월_결산이_아니면_예외() {
		assertNull(Reports.pick(Reports.periods(List.of(r("분기보고서 (2026.03)", "20260515000003")), "20261231")));
		assertThrows(IllegalArgumentException.class,
				() -> Reports.periods(List.of(r("사업보고서 (2026.03)", "20260620000001")), "20261231"));
	}
}
