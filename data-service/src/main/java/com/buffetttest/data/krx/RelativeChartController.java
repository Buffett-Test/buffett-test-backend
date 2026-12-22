package com.buffetttest.data.krx;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** HTTP only: each route hands over to {@link RelativeChartService}. */
@RestController
class RelativeChartController {

	private final RelativeChartService service;

	RelativeChartController(RelativeChartService service) {
		this.service = service;
	}

	@GetMapping("/v1/relative-chart")
	Map<String, Object> chart(@RequestParam String stockCode, @RequestParam String priceDate) {
		return service.chart(stockCode, priceDate);
	}
}
