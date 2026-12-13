package com.buffetttest.notification;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal publication API (decision record §30): reached by the evaluation service only, never routed by the gateway
 * nor exposed by the home server.
 */
@RestController
class PublicationController {

	private final PublicationService publications;
	private final AdminAlerts alerts;

	PublicationController(PublicationService publications, AdminAlerts alerts) {
		this.publications = publications;
		this.alerts = alerts;
	}

	@PostMapping("/v1/publications")
	ResponseEntity<PublicationService.Accepted> publish(@RequestBody Map<String, Object> body) {
		return ResponseEntity.accepted().body(publications.accept(body));
	}

	@GetMapping("/v1/publications/{selectionId}")
	PublicationService.Status status(@PathVariable String selectionId) {
		return publications.status(selectionId).orElseThrow(PublicationRejected::notFound);
	}

	@PostMapping("/v1/admin-alerts")
	ResponseEntity<Void> alert(@RequestBody Map<String, Object> body) {
		alerts.send(AdminAlerts.Alert.parse(body));
		return ResponseEntity.accepted().build();
	}

	@ExceptionHandler(PublicationRejected.class)
	ResponseEntity<Map<String, String>> rejected(PublicationRejected ex) {
		return ResponseEntity.status(ex.status()).body(Map.of("error", ex.code()));
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException ex) {
		return rejected(PublicationRejected.invalid("unreadable body"));
	}
}
