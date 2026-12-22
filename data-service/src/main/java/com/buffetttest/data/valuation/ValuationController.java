package com.buffetttest.data.valuation;

import java.time.OffsetDateTime;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** HTTP only: each route hands over to {@link ValuationService}. */
@RestController
class ValuationController {

	private final ValuationService service;

	ValuationController(ValuationService service) {
		this.service = service;
	}

	@PostMapping("/admin/krx/backfill")
	Map<String, Object> backfill(@RequestParam String from, @RequestParam String to) throws InterruptedException {
		return service.backfill(from, to);
	}

	@GetMapping("/v1/screening-metrics")
	Map<String, Object> screening(@RequestParam("priceDate") String requested, @RequestParam OffsetDateTime asOf) {
		return service.screening(requested, asOf);
	}

	@GetMapping("/v1/valuation")
	Map<String, Object> valuation(@RequestParam String stockCode, @RequestParam("priceDate") String requested, @RequestParam OffsetDateTime asOf) {
		return service.valuation(stockCode, requested, asOf);
	}
}
