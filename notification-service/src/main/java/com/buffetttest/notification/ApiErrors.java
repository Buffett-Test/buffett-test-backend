package com.buffetttest.notification;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** {@link RequestRejected} as {@code {"error": code}} with its HTTP status, for every controller (decision record §30). */
@RestControllerAdvice
public class ApiErrors {

	@ExceptionHandler(RequestRejected.class)
	public static ResponseEntity<Map<String, String>> rejected(RequestRejected ex) {
		return ResponseEntity.status(ex.status()).body(Map.of("error", ex.code()));
	}
}
