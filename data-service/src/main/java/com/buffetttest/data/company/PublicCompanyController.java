package com.buffetttest.data.company;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** HTTP only: each route hands over to {@link PublicCompanyService}. */
@RestController
class PublicCompanyController {

	private final PublicCompanyService service;

	PublicCompanyController(PublicCompanyService service) {
		this.service = service;
	}

	@GetMapping("/v1/public/companies")
	Map<String, Object> companies() {
		return service.companies();
	}

	@PostMapping("/admin/public/ratios/refresh")
	Map<String, Object> refreshRatios() {
		return service.refreshRatios();
	}

	@GetMapping("/v1/public/companies/{stockCode}")
	Map<String, Object> company(@PathVariable String stockCode) {
		return service.company(stockCode);
	}
}
