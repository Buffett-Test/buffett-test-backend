package com.buffetttest.data.constituent;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

// 코스피200·코스닥150 근사 구성종목. 6·12월 정기 변경 때 관리자가 갱신을 한 번 부른다 (결정 기록 2026-11-26).
@RestController
class ConstituentController {

	// 시장, KRX 일별매매정보 경로, 지수 크기, 완충 폭(크기의 10%)
	private record Market(String name, String path, int size, int buffer) {}

	private static final List<Market> MARKETS = List.of(
			new Market("KOSPI", "stk_bydd_trd", 200, 20),
			new Market("KOSDAQ", "ksq_bydd_trd", 150, 15));

	private static final ParameterizedTypeReference<Map<String, List<Map<String, String>>>> KRX =
			new ParameterizedTypeReference<>() {};

	private final JdbcClient jdbc;
	private final RestClient krx;

	ConstituentController(JdbcClient jdbc, @Value("${krx.url}") String url, @Value("${krx.key}") String key) {
		this.jdbc = jdbc;
		this.krx = RestClient.builder().baseUrl(url).defaultHeader("AUTH_KEY", key).build();
	}

	/** 그날 편입돼 있던 종목 */
	@GetMapping("/v1/constituents")
	List<Map<String, Object>> list(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
		return jdbc.sql("""
				SELECT market, stock_code AS "stockCode", name, start_date::text AS "startDate", basis
				FROM constituent
				WHERE start_date <= :d AND (end_date IS NULL OR end_date > :d)
				ORDER BY market, stock_code""")
				.param("d", date)
				.query().listOfRows();
	}

	/**
	 * baseDate(YYYYMMDD, 거래일) 시가총액으로 다시 선정하고 startDate부터 적용한다.
	 * 같은 인자로 다시 불러도 결과가 같다(이미 반영된 종목은 그대로).
	 */
	// ponytail: 인증 없음. Gateway·관리자 OAuth(A07) 전까지 /admin 경로는 로컬에서만 쓴다
	@PostMapping("/admin/constituents/refresh")
	@Transactional
	Map<String, Object> refresh(@RequestParam String baseDate,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate) {
		Map<String, Object> result = new java.util.LinkedHashMap<>();
		for (Market m : MARKETS) {
			List<Map<String, String>> rows = krx.get().uri("/{path}?basDd={d}", m.path(), baseDate)
					.retrieve().body(KRX).get("OutBlock_1");
			if (rows == null || rows.isEmpty()) {
				throw new ResponseStatusException(BAD_REQUEST, "KRX 시세 없음 (휴장일이거나 아직 공개 전): " + m.name() + " " + baseDate);
			}
			Map<String, Selection.Stock> stocks = rows.stream()
					.filter(Selection::eligible)
					.map(r -> new Selection.Stock(r.get("ISU_CD"), r.get("ISU_NM"), Long.parseLong(r.get("MKTCAP"))))
					.collect(Collectors.toMap(Selection.Stock::code, Function.identity()));

			Set<String> current = new HashSet<>(jdbc.sql(
					"SELECT stock_code FROM constituent WHERE market = ? AND end_date IS NULL")
					.param(m.name()).query(String.class).list());
			Set<String> picked = Selection.select(List.copyOf(stocks.values()), current, m.size(), m.buffer());

			List<String> out = Selection.diff(current, picked);
			List<String> in = Selection.diff(picked, current);
			for (String code : out) {
				// 같은 적용일로 다시 선정하면 그날 넣은 행은 기간이 0일이라 지운다
				jdbc.sql("DELETE FROM constituent WHERE market = ? AND stock_code = ? AND end_date IS NULL AND start_date >= ?")
						.params(m.name(), code, startDate).update();
				jdbc.sql("UPDATE constituent SET end_date = ? WHERE market = ? AND stock_code = ? AND end_date IS NULL")
						.params(startDate, m.name(), code).update();
			}
			for (String code : in) {
				jdbc.sql("INSERT INTO constituent (market, stock_code, name, start_date, basis) VALUES (?, ?, ?, ?, ?)")
						.params(m.name(), code, stocks.get(code).name(), startDate, "MKTCAP_APPROX " + baseDate).update();
			}
			result.put(m.name(), Map.of("size", picked.size(), "added", in, "removed", out));
		}
		return result;
	}
}
