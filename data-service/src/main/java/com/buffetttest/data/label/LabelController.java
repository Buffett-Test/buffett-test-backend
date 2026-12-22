package com.buffetttest.data.label;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** HTTP only: each route hands over to {@link LabelService}. */
@RestController
class LabelController {

	private final LabelService service;

	LabelController(LabelService service) {
		this.service = service;
	}

	@PostMapping("/admin/labels/run")
	Map<String, Object> run(@RequestParam(required = false) String stockCode, @RequestParam String baseDate) {
		return service.run(stockCode, baseDate);
	}

	@GetMapping("/admin/labels")
	List<Map<String, Object>> list(@RequestParam(defaultValue = "PENDING_REVIEW") String status) {
		return service.list(status);
	}

	@PostMapping("/admin/labels/approve")
	Map<String, Object> approve(@RequestBody Map<String, Object> body) {
		return service.approve(body);
	}
}
