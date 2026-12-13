package com.buffetttest.data;

import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

/**
 * 공개 API(/v1/public/**)의 예상치 못한 오류는 사유를 감춘다. include-message: always라 DART·ECOS 호출 오류 메시지에
 * 든 요청 URL(인증키 포함)이 밖으로 나갈 수 있다. 내부 경로와 의도한 상태 오류(404·409)는 그대로 둔다
 */
@RestControllerAdvice
class PublicErrors {

	@ExceptionHandler(RuntimeException.class)
	ResponseEntity<Map<String, Object>> handle(RuntimeException e, HttpServletRequest req) {
		if (e instanceof ResponseStatusException || !req.getRequestURI().startsWith("/v1/public/")) {
			throw e;
		}
		return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
				.body(Map.of("status", 502, "error", "Bad Gateway", "message", "데이터를 불러오지 못했습니다", "path", req.getRequestURI()));
	}
}
