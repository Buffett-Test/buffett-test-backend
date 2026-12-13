package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.Elements.obj;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 공개 영역 API(웹 화면 설계 5절). 현재 구성종목만, KRX 시세·판단 없음 */
@RestController
public class PublicCompanyController {

	private static final String CURRENT = "FROM constituent WHERE end_date IS NULL";

	private final JdbcClient jdbc;
	private final ElementsController elements;

	PublicCompanyController(JdbcClient jdbc, ElementsController elements) {
		this.jdbc = jdbc;
		this.elements = elements;
	}

	@GetMapping("/v1/public/companies")
	public Map<String, Object> companies() {
		// basis 예: MKTCAP_APPROX 20261210
		String basis = jdbc.sql("SELECT max(basis) " + CURRENT).query(String.class).single();
		String on = basis == null ? null : LocalDate.parse(basis.substring(basis.lastIndexOf(' ') + 1), DateTimeFormatter.BASIC_ISO_DATE).toString();
		List<Map<String, Object>> list = jdbc.sql("""
				SELECT c.market, c.stock_code AS "stockCode", c.name, r.period, r.roe, r.operating_margin AS "operatingMargin",
				    r.debt_ratio AS "debtRatio"
				FROM constituent c LEFT JOIN public_ratio r ON r.stock_code = c.stock_code
				WHERE c.end_date IS NULL ORDER BY c.market, c.name""").query().listOfRows();
		return obj("basis", "시가총액 기준 선정", "selectedOn", on, "companies", list);
	}

	/** 목록용 비율을 현재 구성종목 전체에 대해 다시 계산한다. 주간 수집이 부르며, 수집 전인 기업은 건너뛴다 */
	@PostMapping("/admin/public/ratios/refresh")
	@SuppressWarnings("unchecked")
	public Map<String, Object> refreshRatios() {
		String today = LocalDate.now(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.BASIC_ISO_DATE);
		List<String> codes = jdbc.sql("SELECT stock_code " + CURRENT + " ORDER BY 1").query(String.class).list();
		int saved = 0;
		List<String> skipped = new ArrayList<>();
		for (String code : codes) {
			Map<String, Object> r;
			try {
				r = PublicCompany.latestAnnual((List<Map<String, Object>>) PublicCompany.of(elements.elements(code, today, false), Map.of()).get("ratios"));
			} catch (RuntimeException e) {
				r = null;
			}
			if (r == null) {
				skipped.add(code);
				continue;
			}
			jdbc.sql("""
					INSERT INTO public_ratio (stock_code, period, roe, operating_margin, debt_ratio) VALUES (?, ?, ?, ?, ?)
					ON CONFLICT (stock_code) DO UPDATE SET period = EXCLUDED.period, roe = EXCLUDED.roe,
					    operating_margin = EXCLUDED.operating_margin, debt_ratio = EXCLUDED.debt_ratio, computed_at = now()""")
					.params(code, r.get("period"), r.get("roe"), r.get("operatingMargin"), r.get("debtRatio")).update();
			saved++;
		}
		return Map.of("saved", saved, "skipped", skipped);
	}

	// ponytail: 요청마다 저장된 원본으로 다시 계산한다(0.1초 안팎). 방문이 늘면 주간 수집 때 미리 만들어 둔다
	@GetMapping("/v1/public/companies/{stockCode}")
	public Map<String, Object> company(@PathVariable String stockCode) {
		Map<String, Object> company = jdbc.sql("SELECT name, market " + CURRENT + " AND stock_code = ?").param(stockCode)
				.query().listOfRows().stream().findFirst()
				.orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "목록에 없는 종목: " + stockCode));
		String today = LocalDate.now(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.BASIC_ISO_DATE);
		try {
			return PublicCompany.of(elements.elements(stockCode, today, false), company);
		} catch (ResponseStatusException e) {
			// 관리자 경로가 담긴 메시지를 공개 응답에 내보내지 않는다
			throw e.getStatusCode() == CONFLICT ? new ResponseStatusException(CONFLICT, "아직 수집하지 않은 기업") : e;
		}
	}
}
