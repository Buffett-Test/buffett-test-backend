package com.buffetttest.data.outlook;

import java.time.OffsetDateTime;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** HTTP only: each route hands over to {@link SectorOutlookService}. */
@RestController
class SectorOutlookController {

	private final SectorOutlookService service;

	SectorOutlookController(SectorOutlookService service) {
		this.service = service;
	}

	@GetMapping("/v1/sector-outlook")
	Map<String, Object> outlook(@RequestParam(required = false) String sector, @RequestParam OffsetDateTime asOf) {
		return service.outlook(sector, asOf);
	}
}
