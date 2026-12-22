package com.buffetttest.data.ecos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class MacroServiceTest {

	@Test
	void 연결에_실패해도_인증키가_든_주소를_오류에_남기지_않는다() {
		MacroService service = new MacroService(null, null, "http://127.0.0.1:9", "s3cret");
		ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.get("722Y001/D/20261201/20261218/0101000"));
		assertEquals(502, ex.getStatusCode().value());
		assertFalse((ex.getMessage() + ex.getCause()).contains("s3cret"), ex.getMessage());
	}
}
