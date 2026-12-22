package com.buffetttest.data.dart;

import java.io.IOException;
import java.util.Map;
import javax.xml.stream.XMLStreamException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** HTTP only: each route hands over to {@link DartService}. */
@RestController
class DartController {

	private final DartService service;

	DartController(DartService service) {
		this.service = service;
	}

	@PostMapping("/admin/dart/corp-codes/refresh")
	Map<String, Object> refreshCorpCodes() throws IOException, XMLStreamException {
		return service.refreshCorpCodes();
	}

	@PostMapping("/admin/dart/collect")
	Map<String, Object> collect(@RequestParam String stockCode, @RequestParam String baseDate) {
		return service.collect(stockCode, baseDate);
	}
}
