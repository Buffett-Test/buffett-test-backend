package com.buffetttest.data.krx;

import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.buffetttest.data.krx.PriceHistory.Day;

/** 내부 전용(Gateway 미노출). 평가 서비스가 리포트를 발급할 때 후보마다 불러 본문 relativeChart로 넣는다(결정 기록 32절) */
@RestController
public class RelativeChartController {

	private final JdbcClient jdbc;
	private final Map<String, String> sectorOf;

	RelativeChartController(JdbcClient jdbc) throws IOException {
		this.jdbc = jdbc;
		try (var in = new BufferedReader(new InputStreamReader(new ClassPathResource("sector.csv").getInputStream(), StandardCharsets.UTF_8))) {
			this.sectorOf = in.lines().filter(l -> !l.startsWith("#") && !l.isBlank()).map(l -> l.split(",", 2))
					.collect(Collectors.toMap(p -> p[0], p -> p[1]));
		}
	}

	/** 32절 섹터(비중 1위 라벨). 대응표에 없으면 null. 스냅샷의 업종 동향(E19)도 이 섹터로 고른다 */
	public String sectorOf(String stockCode) {
		return sectorOf.get(stockCode);
	}

	/** priceDate는 YYYYMMDD(평가 입력 스냅샷의 시세 기준일) */
	@GetMapping("/v1/relative-chart")
	public Map<String, Object> chart(@RequestParam String stockCode, @RequestParam String priceDate) {
		Map<String, String> marketOf = new HashMap<>();
		jdbc.sql("SELECT stock_code, market FROM constituent WHERE end_date IS NULL").query()
				.listOfRows().forEach(r -> marketOf.put((String) r.get("stock_code"), (String) r.get("market")));
		if (!marketOf.containsKey(stockCode)) {
			throw new ResponseStatusException(NOT_FOUND, "현재 구성종목이 아님: " + stockCode);
		}
		String from = LocalDate.parse(priceDate, RelativeChart.YMD).minusYears(1).minusDays(7).format(RelativeChart.YMD);
		Map<String, List<Day>> hist = new LinkedHashMap<>();
		jdbc.sql("""
				SELECT d.isu_cd, d.bas_dd, d.close, coalesce(d.change, 0), coalesce(d.volume, 0), d.list_shrs
				FROM krx_daily d JOIN constituent c ON c.stock_code = d.isu_cd AND c.end_date IS NULL
				WHERE d.bas_dd >= ? AND d.bas_dd <= ? AND d.close > 0 AND d.list_shrs > 0 ORDER BY d.isu_cd, d.bas_dd""")
				.params(from, priceDate)
				.query((rs, i) -> Map.entry(rs.getString(1), new Day(rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6))))
				.list().forEach(e -> hist.computeIfAbsent(e.getKey(), k -> new java.util.ArrayList<>()).add(e.getValue()));
		try {
			return RelativeChart.build(stockCode, hist, marketOf, sectorOf, priceDate);
		} catch (IllegalArgumentException e) {
			throw new ResponseStatusException(UNPROCESSABLE_ENTITY, e.getMessage());
		}
	}
}
