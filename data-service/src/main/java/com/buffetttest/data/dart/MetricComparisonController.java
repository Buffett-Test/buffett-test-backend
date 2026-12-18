package com.buffetttest.data.dart;

import static org.springframework.http.HttpStatus.NOT_FOUND;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.buffetttest.data.krx.RelativeChartController;

/**
 * 리포트 당시 지표의 시장·섹터 중앙값(결정 기록 41절). 내부 전용(Gateway 미노출). 평가 서비스가 리포트 발급 때 후보마다 부른다
 */
@RestController
class MetricComparisonController {

	private static final Logger log = LoggerFactory.getLogger(MetricComparisonController.class);

	private final JdbcClient jdbc;
	private final ValuationController valuation;
	private final RelativeChartController sectors;
	// 한 리포트의 후보들은 같은 priceDate·asOf로 부르므로 구성종목 전체 지표를 한 번만 계산한다
	// ponytail: 마지막 한 조합만 메모리에 둔다. 재시작하면 다시 계산(350곳, 수십 초)
	private final Map<String, List<MetricComparison.Peer>> cache = new ConcurrentHashMap<>();

	MetricComparisonController(JdbcClient jdbc, ValuationController valuation, RelativeChartController sectors) {
		this.jdbc = jdbc;
		this.valuation = valuation;
		this.sectors = sectors;
	}

	/** priceDate: 스냅샷 시세 기준일(YYYYMMDD). asOf: 자료 마감 */
	@GetMapping("/v1/metric-comparison")
	Map<String, Object> comparison(@RequestParam String stockCode, @RequestParam String priceDate, @RequestParam OffsetDateTime asOf) {
		String key = priceDate + "|" + asOf.toInstant();
		List<MetricComparison.Peer> peers = cache.get(key);
		if (peers == null) {
			peers = peers(priceDate, asOf);
			cache.clear();
			cache.put(key, peers);
		}
		if (peers.stream().noneMatch(p -> p.stockCode().equals(stockCode))) {
			throw new ResponseStatusException(NOT_FOUND, "현재 구성종목이 아니거나 지표 계산 실패: " + stockCode);
		}
		return Map.of("stockCode", stockCode, "metrics", MetricComparison.compare(stockCode, peers));
	}

	@SuppressWarnings("unchecked")
	private List<MetricComparison.Peer> peers(String priceDate, OffsetDateTime asOf) {
		List<Map<String, String>> members = jdbc.sql("SELECT stock_code, market FROM constituent WHERE end_date IS NULL")
				.query((rs, i) -> Map.of("stockCode", rs.getString(1), "market", rs.getString(2))).list();
		List<MetricComparison.Peer> out = new ArrayList<>();
		for (Map<String, String> m : members) {
			try {
				Map<String, Object> v = (Map<String, Object>) ((Map<String, Object>) valuation.valuation(m.get("stockCode"), priceDate, asOf)
						.get("sections")).get("valuation");
				out.add(new MetricComparison.Peer(m.get("stockCode"), m.get("market"), sectors.sectorOf(m.get("stockCode")),
						(List<Map<String, Object>>) v.get("annualMetrics")));
			} catch (RuntimeException e) {
				// 수집 전·시세 없음 기업은 비교에서 뺀다
				log.debug("지표 비교 제외 {}: {}", m.get("stockCode"), e.getMessage());
			}
		}
		return out;
	}
}
