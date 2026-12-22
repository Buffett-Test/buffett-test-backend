package com.buffetttest.notification.publication;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import com.buffetttest.notification.ApiErrors;
import com.buffetttest.notification.RequestRejected;

/**
 * Internal publication API (decision record §30): reached by the evaluation service only, never routed by the gateway
 * nor exposed by the home server.
 */
@RestController
class PublicationController {

	private final PublicationService publications;

	PublicationController(PublicationService publications) {
		this.publications = publications;
	}

	@PostMapping("/v1/publications")
	ResponseEntity<PublicationService.Accepted> publish(@RequestBody Map<String, Object> body) {
		return ResponseEntity.accepted().body(publications.accept(body));
	}

	@GetMapping("/v1/publications/{selectionId}")
	PublicationService.Status status(@PathVariable String selectionId) {
		return publications.status(selectionId).orElseThrow(RequestRejected::notFound);
	}



	@ExceptionHandler(HttpMessageNotReadableException.class)
	ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException ex) {
		return ApiErrors.rejected(RequestRejected.invalid("unreadable body"));
	}
}
