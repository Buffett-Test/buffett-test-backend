package com.buffetttest.notification;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin resend of a channel post (backend #50), called by the Telegram admin chat. Internal route, not routed by the
 * gateway (decision record §44).
 */
@RestController
class PublicationAdminController {

	private final PublicationResends resends;

	PublicationAdminController(PublicationResends resends) {
		this.resends = resends;
	}

	/** {@code {"confirmedNotPosted": true}} is needed for an UNKNOWN post; anything but an explicit true is not it. */
	@PostMapping("/admin/publications/{selectionId}/resend")
	PublicationResends.Result resend(@PathVariable String selectionId,
			@RequestBody(required = false) Map<String, Object> body) {
		return resends.resend(selectionId, body != null && Boolean.TRUE.equals(body.get("confirmedNotPosted")));
	}

	@ExceptionHandler(PublicationRejected.class)
	ResponseEntity<Map<String, String>> rejected(PublicationRejected ex) {
		return ResponseEntity.status(ex.status()).body(Map.of("error", ex.code()));
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException ex) {
		return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
	}
}
