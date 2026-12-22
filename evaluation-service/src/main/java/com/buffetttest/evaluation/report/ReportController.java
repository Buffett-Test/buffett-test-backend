package com.buffetttest.evaluation.report;

import java.util.Map;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Report lookup by token for the private web area. A malformed, unknown and revoked token get the same 404, so a
 * response does not tell which tokens once existed. Responses are not cached or indexed and send no referrer.
 */
@RestController
class ReportController {

	private static final Map<String, Object> NOT_FOUND = Map.of("error", "REPORT_NOT_FOUND");

	private final ReportService reports;

	ReportController(ReportService reports) {
		this.reports = reports;
	}

	@GetMapping("/v1/reports/{token}")
	ResponseEntity<Map<String, Object>> report(@PathVariable String token) {
		var body = reports.lookup(token);
		return ResponseEntity.status(body.isPresent() ? HttpStatus.OK : HttpStatus.NOT_FOUND)
				.cacheControl(CacheControl.noStore())
				.header("X-Robots-Tag", "noindex, nofollow")
				.header("Referrer-Policy", "no-referrer")
				.body(body.orElse(NOT_FOUND));
	}
}
