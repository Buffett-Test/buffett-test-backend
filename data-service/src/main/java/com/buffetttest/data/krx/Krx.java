package com.buffetttest.data.krx;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/** KRX 일별매매정보(유가증권·코스닥). 받은 거래일은 krx_daily에 남겨 다시 부르지 않는다 */
@Component
public class Krx {

	public static final Map<String, String> PATHS = Map.of("KOSPI", "stk_bydd_trd", "KOSDAQ", "ksq_bydd_trd");

	private static final ParameterizedTypeReference<Map<String, List<Map<String, String>>>> BODY =
			new ParameterizedTypeReference<>() {};

	private final JdbcClient jdbc;
	private final RestClient http;

	Krx(JdbcClient jdbc, @Value("${krx.url}") String url, @Value("${krx.key}") String key) {
		this.jdbc = jdbc;
		this.http = RestClient.builder().baseUrl(url).defaultHeader("AUTH_KEY", key).build();
	}

	/** 그 거래일의 한 시장 원본 행. 휴장일이거나 아직 공개 전이면 400 */
	public List<Map<String, String>> day(String market, String basDd) {
		List<Map<String, String>> rows = http.get().uri("/{path}?basDd={d}", PATHS.get(market), basDd)
				.retrieve().body(BODY).get("OutBlock_1");
		if (rows == null || rows.isEmpty()) {
			throw new ResponseStatusException(BAD_REQUEST, "KRX 시세 없음 (휴장일이거나 아직 공개 전): " + market + " " + basDd);
		}
		for (Map<String, String> r : rows) {
			jdbc.sql("""
					INSERT INTO krx_daily VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""")
					.params(basDd, r.get("ISU_CD"), market, r.get("ISU_NM"), r.getOrDefault("SECT_TP_NM", ""),
							num(r.get("TDD_CLSPRC")), num(r.get("CMPPREVDD_PRC")), num(r.get("ACC_TRDVOL")),
							num(r.get("MKTCAP")), num(r.get("LIST_SHRS")))
					.update();
		}
		return rows;
	}

	private static Long num(String s) {
		return s == null || s.isBlank() || s.equals("-") ? null : Long.valueOf(s.replace(",", ""));
	}
}
