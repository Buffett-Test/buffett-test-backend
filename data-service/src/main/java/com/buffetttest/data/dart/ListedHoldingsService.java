package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.DartClient.rows;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.buffetttest.data.dart.Reports.Period;
import com.buffetttest.data.krx.Krx;

/** ⑮ 상장 보유지분 목록. 상장사 이름과 KRX 상장주식수를 찾아 {@link ListedHoldings}에 넘긴다. 스냅샷 절과 지주 판정이 함께 쓴다 */
@Service
public class ListedHoldingsService {

	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

	private final JdbcClient jdbc;
	private final DartClient dart;
	private final Krx krx;

	ListedHoldingsService(JdbcClient jdbc, DartClient dart, Krx krx) {
		this.jdbc = jdbc;
		this.dart = dart;
		this.krx = krx;
	}

	/** 상장 보유 목록과 수량 기준일(보고기간 말, yyyy-MM-dd) */
	public record Holdings(String sharesAsOf, List<Map<String, Object>> items) {}

	/**
	 * 사전 선별의 지주 판정용(결정 기록 26절): ⑮ 상장 자회사 보유 목록만 만든다. 정기보고서를 수집하지 않았거나 보유 현황 보고서가 없으면 null
	 */
	public Holdings of(String corp, String baseDate) {
		List<Map<String, String>> saved = jdbc.sql("SELECT rcept_no, report_nm, rcept_dt FROM dart_report WHERE corp_code = ?").param(corp)
				.query((rs, i) -> Map.of("rcept_no", rs.getString(1), "report_nm", rs.getString(2), "rcept_dt", rs.getString(3))).list();
		Reports.Picked p = Reports.pick(Reports.periods(saved, baseDate));
		if (p == null || p.holding() == null) {
			return null;
		}
		List<Map<String, String>> rows = Corrections.beforeDeadline(rows(dart.periodic("otrCprInvstmntSttus", corp, p.holding())), baseDate,
				"otrCprInvstmntSttus " + p.holding(), new ArrayList<>());
		return new Holdings(p.holding().end(), items(rows, p.holding()));
	}

	/** 보고서의 타법인 출자 현황 행 → ⑮ 항목. 보고기간 말의 상장주식수로 수량을 검산한다 */
	List<Map<String, Object>> items(List<Map<String, String>> stakeRows, Period holding) {
		String holdingEnd = holding.year() + (holding.month() == 6 ? "0630" : "1231");
		ensurePrices(holdingEnd);
		return ListedHoldings.items(stakeRows, listedCompanies(holdingEnd));
	}

	/** 기준일 이전 KRX 상장주식수가 없으면 가까운 거래일을 받아 둔다 (최대 열흘 전까지) */
	private void ensurePrices(String date) {
		Integer stored = jdbc.sql("SELECT count(*) FROM krx_daily WHERE bas_dd <= ? AND bas_dd > ?")
				.params(date, LocalDate.parse(date, YMD).minusDays(10).format(YMD)).query(Integer.class).single();
		if (stored > 0) {
			return;
		}
		for (LocalDate d = LocalDate.parse(date, YMD); d.isAfter(LocalDate.parse(date, YMD).minusDays(10)); d = d.minusDays(1)) {
			try {
				for (String market : Krx.PATHS.keySet()) {
					krx.day(market, d.format(YMD));
				}
				return;
			} catch (ResponseStatusException holiday) {
				// 휴장일
			}
		}
	}

	/** 정규화한 법인명 → 종목코드·상장주식수 */
	private ListedCompanies listedCompanies(String date) {
		return ListedCompanies.of(jdbc.sql("""
				SELECT c.stock_code, c.corp_name, k.list_shrs, k.bas_dd
				FROM dart_corp c LEFT JOIN LATERAL (SELECT list_shrs, bas_dd FROM krx_daily k
				    WHERE k.isu_cd = c.stock_code AND k.bas_dd <= ? ORDER BY bas_dd DESC LIMIT 1) k ON true""").param(date)
				.query((rs, i) -> new ListedCompanies.Corp(rs.getString(2),
						new ListedCompanies.Listed(rs.getString(1), rs.getObject(3) == null ? null : rs.getLong(3)), rs.getString(4)))
				.list());
	}
}
