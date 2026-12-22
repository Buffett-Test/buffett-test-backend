package com.buffetttest.data.ecos;

import java.time.OffsetDateTime;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** HTTP only: each route hands over to {@link MacroService}. */
@RestController
class MacroController {

	private final MacroService service;

	MacroController(MacroService service) {
		this.service = service;
	}

	@GetMapping("/v1/macro")
	Map<String, Object> macro(@RequestParam OffsetDateTime asOf) throws InterruptedException {
		return service.macro(asOf);
	}

	@GetMapping("/v1/public/macro")
	Map<String, Object> history() throws InterruptedException {
		return service.history();
	}
}
