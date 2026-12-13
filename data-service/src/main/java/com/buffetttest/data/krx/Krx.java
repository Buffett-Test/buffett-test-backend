package com.buffetttest.data.krx;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

/** KRX 일별매매정보(유가증권·코스닥). 받은 거래일은 krx_daily, 받은 기록(휴장일 포함)은 krx_fetch에 남겨 다시 부르지 않는다 */
@Component
public class Krx {

	public static final Map<String, String> PATHS = Map.of("KOSPI", "stk_bydd_trd", "KOSDAQ", "ksq_bydd_trd");

	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;
	private static final ZoneOffset KST = ZoneOffset.ofHours(9);
	private static final ParameterizedTypeReference<Map<String, List<Map<String, String>>>> BODY =
			new ParameterizedTypeReference<>() {};

	private final JdbcClient jdbc;
	private final JdbcTemplate batch;
	private final RestClient http;

	Krx(JdbcClient jdbc, JdbcTemplate batch, @Value("${krx.url}") String url, @Value("${krx.key}") String key) {
		this.jdbc = jdbc;
		this.batch = batch;
		this.http = RestClient.builder().baseUrl(url).defaultHeader("AUTH_KEY", key).build();
	}

	/** 그 거래일의 한 시장 원본 행. 휴장일이거나 아직 공개 전이면 400 */
	public List<Map<String, String>> day(String market, String basDd) {
		List<Map<String, String>> rows = http.get().uri("/{path}?basDd={d}", PATHS.get(market), basDd)
				.retrieve().body(BODY).get("OutBlock_1");
		pause(); // 데이터 소스 정리 3절 12: 연속 호출 간격. 모든 호출 경로(백필·구성종목·보유지분 시세)에 적용
		if (rows == null || rows.isEmpty()) {
			// 공개 시각 전의 빈 응답은 아직 안 올라온 것이라 기록하지 않는다. 지난 뒤의 빈 응답은 휴장일
			if (published(basDd, LocalDateTime.now(KST))) {
				jdbc.sql("INSERT INTO krx_fetch (bas_dd, market, rows) VALUES (?, ?, 0) ON CONFLICT DO NOTHING").params(basDd, market).update();
			}
			throw new ResponseStatusException(BAD_REQUEST, "KRX 시세 없음 (휴장일이거나 아직 공개 전): " + market + " " + basDd);
		}
		batch.batchUpdate("INSERT INTO krx_daily VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING", rows, 1000, (ps, r) -> {
			ps.setString(1, basDd);
			ps.setString(2, r.get("ISU_CD"));
			ps.setString(3, market);
			ps.setString(4, r.get("ISU_NM"));
			ps.setString(5, r.getOrDefault("SECT_TP_NM", ""));
			ps.setObject(6, num(r.get("TDD_CLSPRC")));
			ps.setObject(7, num(r.get("CMPPREVDD_PRC")));
			ps.setObject(8, num(r.get("ACC_TRDVOL")));
			ps.setObject(9, num(r.get("MKTCAP")));
			ps.setObject(10, num(r.get("LIST_SHRS")));
		});
		jdbc.sql("INSERT INTO krx_fetch (bas_dd, market, rows) VALUES (?, ?, ?) ON CONFLICT (bas_dd, market) DO UPDATE SET rows = EXCLUDED.rows")
				.params(basDd, market, rows.size()).update();
		return rows;
	}

	/** 그날 시세가 공개됐을 시각(다음 평일 08:00 KST, KRX FAQ)이 지났는지. ponytail: 다음 평일이 휴장이어도 그 08:00으로 본다 */
	static boolean published(String basDd, LocalDateTime nowKst) {
		LocalDate next = LocalDate.parse(basDd, YMD).plusDays(1);
		while (next.getDayOfWeek().getValue() > 5) {
			next = next.plusDays(1);
		}
		return !nowKst.isBefore(next.atTime(8, 0));
	}

	/**
	 * requested 이하 가장 가까운 거래일. 휴장일(행 0)은 건너뛰고(결정 기록 16·36절: 기준일(금요일) 휴장이면 직전 거래일 종가),
	 * 아직 모르는 날(rowsOn이 null)을 만나면 null. 최대 열흘 전까지 본다
	 */
	static String lastTradingDay(String requested, java.util.function.Function<String, Integer> rowsOn) {
		LocalDate d = LocalDate.parse(requested, YMD);
		for (int i = 0; i < 10; i++, d = d.minusDays(1)) {
			if (d.getDayOfWeek().getValue() > 5) {
				continue;
			}
			Integer rows = rowsOn.apply(d.format(YMD));
			if (rows == null) {
				return null;
			}
			if (rows > 0) {
				return d.format(YMD);
			}
		}
		return null;
	}

	/** 배치 공통 종가 거래일. 필요한 날은 받아 둔다. 공개 전이면 409 */
	public String tradingDay(String requested) {
		String day = lastTradingDay(requested, d -> {
			for (String market : PATHS.keySet()) {
				if (jdbc.sql("SELECT count(*) FROM krx_fetch WHERE bas_dd = ? AND market = ?").params(d, market).query(Integer.class).single() == 0) {
					try {
						day(market, d);
					} catch (ResponseStatusException emptyDay) {
						// 휴장일이면 day()가 0행으로 기록했다
					}
				}
			}
			// 두 시장 모두 기록돼야 판단한다
			return jdbc.sql("SELECT CASE WHEN count(*) = 2 THEN max(rows) END FROM krx_fetch WHERE bas_dd = ?").param(d)
					.query((rs, i) -> (Integer) rs.getObject(1)).list().getFirst();
		});
		if (day == null) {
			throw new ResponseStatusException(CONFLICT, "KRX 시세가 아직 공개 전이거나 열흘 안에 거래일 없음: " + requested);
		}
		return day;
	}

	/**
	 * from~to 평일 중 받지 않은 날을 두 시장 모두 받는다. 호출 간격은 day()가 둔다.
	 * 반환: 새로 부른 횟수
	 */
	public int backfill(LocalDate from, LocalDate to) throws InterruptedException {
		int calls = 0;
		for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
			if (d.getDayOfWeek().getValue() > 5) {
				continue;
			}
			for (String market : PATHS.keySet()) {
				String day = d.format(YMD);
				if (jdbc.sql("SELECT count(*) FROM krx_fetch WHERE bas_dd = ? AND market = ?").params(day, market).query(Integer.class).single() > 0) {
					continue;
				}
				try {
					day(market, day);
				} catch (ResponseStatusException holiday) {
					// 휴장일
				}
				calls++;
			}
		}
		return calls;
	}

	/** from~to 평일 중 한 시장이라도 받지 않은 날 수. 0이 아니면 수정종가·수익률이 틀어지므로 시세 추이를 만들지 않는다 */
	public int missingDays(LocalDate from, LocalDate to) {
		int missing = 0;
		for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
			if (d.getDayOfWeek().getValue() <= 5 && jdbc.sql("SELECT count(*) FROM krx_fetch WHERE bas_dd = ?")
					.param(d.format(YMD)).query(Integer.class).single() < PATHS.size()) {
				missing++;
			}
		}
		return missing;
	}

	/** 종목의 priceDate까지 일별 시세(과거 → priceDate). 종가가 없는 날(거래정지 등)은 뺀다 */
	public List<PriceHistory.Day> history(String stockCode, LocalDate from, String priceDate) {
		return jdbc.sql("""
				SELECT bas_dd, close, coalesce(change, 0), coalesce(volume, 0), list_shrs FROM krx_daily
				WHERE isu_cd = ? AND bas_dd >= ? AND bas_dd <= ? AND close > 0 AND list_shrs > 0 ORDER BY bas_dd""")
				.params(stockCode, from.format(YMD), priceDate)
				.query((rs, i) -> new PriceHistory.Day(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5)))
				.list();
	}

	private static void pause() {
		try {
			Thread.sleep(150);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private static Long num(String s) {
		return s == null || s.isBlank() || s.equals("-") ? null : Long.valueOf(s.replace(",", ""));
	}
}
