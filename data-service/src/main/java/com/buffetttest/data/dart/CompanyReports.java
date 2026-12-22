package com.buffetttest.data.dart;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.server.ResponseStatusException;

import com.buffetttest.data.JsonDoc;
import com.buffetttest.data.dart.Reports.Period;
import com.buffetttest.data.dart.Reports.Report;

/**
 * 한 기업이 기준일까지 접수한 정기보고서와 그중 쓸 보고서, 최근 보고서의 재무제표 구분(CFS·OFS).
 * 수집 전(보고서나 재무 구분이 없음)이면 409로 수집 경로를 알려 준다.
 */
public record CompanyReports(String corp, TreeMap<Period, Report> got, Reports.Picked picked, String fs) {

	public static CompanyReports load(JdbcClient jdbc, String stockCode, String baseDate) {
		String corp = jdbc.sql("SELECT corp_code FROM dart_corp WHERE stock_code = ?").param(stockCode)
				.query(String.class).optional()
				.orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "고유번호 없음: " + stockCode));
		List<Map<String, String>> saved = jdbc.sql("SELECT rcept_no, report_nm, rcept_dt FROM dart_report WHERE corp_code = ?")
				.param(corp)
				.query((rs, i) -> Map.of("rcept_no", rs.getString(1), "report_nm", rs.getString(2), "rcept_dt", rs.getString(3)))
				.list();
		TreeMap<Period, Report> got = Reports.periods(saved, baseDate);
		Reports.Picked picked = Reports.pick(got);
		String fs = picked == null ? null : jdbc.sql("SELECT fs_div FROM dart_report WHERE rcept_no = ?")
				.param(got.get(picked.latest()).rceptNo()).query(String.class).optional().orElse(null);
		if (fs == null) {
			throw new ResponseStatusException(CONFLICT, "수집 전. POST /admin/dart/collect?stockCode=" + stockCode + "&baseDate=" + baseDate);
		}
		return new CompanyReports(corp, got, picked, fs);
	}

	public boolean consolidated() {
		return fs.equals("CFS");
	}

	/** 스냅샷·응답의 basis 블록 */
	public Map<String, Object> basis() {
		return JsonDoc.obj("consolidation", consolidated() ? "CONSOLIDATED" : "SEPARATE", "currency", "KRW", "amountUnit", "WON");
	}
}
