package com.buffetttest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;

class PublicErrorsTest {

	static final RuntimeException LEAK = new ResourceAccessException(
			"I/O error on GET request for \"https://opendart.fss.or.kr/api/list.json?crtfc_key=SECRET\": timeout");

	static MockHttpServletRequest at(String uri) {
		return new MockHttpServletRequest("GET", uri);
	}

	@Test
	void 공개_경로의_예상치_못한_오류는_메시지를_감춘다() {
		var res = new PublicErrors().handle(LEAK, at("/v1/public/companies/005930"));
		assertEquals(HttpStatus.BAD_GATEWAY, res.getStatusCode());
		assertFalse(res.getBody().toString().contains("SECRET"));
		assertFalse(res.getBody().toString().contains("opendart"));
	}

	@Test
	void 내부_경로는_그대로_넘긴다() {
		assertSame(LEAK, assertThrows(RuntimeException.class, () -> new PublicErrors().handle(LEAK, at("/v1/elements"))));
	}

	@Test
	void 공개_경로의_의도한_상태_오류는_그대로_넘긴다() {
		var e = new ResponseStatusException(HttpStatus.CONFLICT, "아직 수집하지 않은 기업");
		assertSame(e, assertThrows(RuntimeException.class, () -> new PublicErrors().handle(e, at("/v1/public/companies/088980"))));
	}
}
