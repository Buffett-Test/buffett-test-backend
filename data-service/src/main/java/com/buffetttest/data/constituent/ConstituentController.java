package com.buffetttest.data.constituent;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** HTTP only: each route hands over to {@link ConstituentService}. */
@RestController
class ConstituentController {

	private final ConstituentService service;

	ConstituentController(ConstituentService service) {
		this.service = service;
	}

	@GetMapping("/v1/constituents")
	List<Map<String, Object>> list(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
		return service.list(date);
	}

	@PostMapping("/admin/constituents/check-listing")
	Map<String, Object> checkListing(@RequestParam String priceDate) {
		return service.checkListing(priceDate);
	}

	@PostMapping("/admin/constituents/refresh")
	Map<String, Object> refresh(@RequestParam String baseDate, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate) {
		return service.refresh(baseDate, startDate);
	}
}
