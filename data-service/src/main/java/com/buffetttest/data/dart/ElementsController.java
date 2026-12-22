package com.buffetttest.data.dart;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** HTTP only: each route hands over to {@link ElementsService}. */
@RestController
class ElementsController {

	private final ElementsService service;

	ElementsController(ElementsService service) {
		this.service = service;
	}

	@GetMapping("/v1/elements")
	Map<String, Object> elements(@RequestParam String stockCode, @RequestParam String baseDate) {
		return service.elements(stockCode, baseDate);
	}
}
