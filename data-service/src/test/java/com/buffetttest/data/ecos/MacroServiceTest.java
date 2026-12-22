package com.buffetttest.data.ecos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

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

	/** 월·분기 요청은 구간 글자가 한 달·한 해 동안 같아서, 받은 날을 넣지 않으면 처음 받은 응답을 계속 쓴다 */
	@Test
	void 월_분기_지표도_기준일이_다르면_새로_받는다() {
		LocalDate day = LocalDate.of(2027, 1, 2);
		for (Macro.Series s : Macro.SERIES) {
			String request = MacroService.request(s, day, day.minusYears(2));
			assertNotEquals(request, MacroService.request(s, day.plusDays(7), day.minusYears(2)), s.key());
			assertEquals(request, MacroService.request(s, day, day.minusYears(2)), s.key());
		}
		assertEquals("200Y102/Q/2025Q1/2027Q4/10111?asOf=2027-01-02", MacroService.request(MacroTest.series("GDP_QOQ"), day, day.minusYears(2)));
		assertEquals("817Y002/D/20250102/20270102/010200000", MacroService.request(MacroTest.series("KTB_3Y"), day, day.minusYears(2)));
	}

	@Test
	void 기준일은_ECOS_주소에_넣지_않는다() throws Exception {
		List<String> paths = new java.util.concurrent.CopyOnWriteArrayList<>();
		var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", ex -> {
			paths.add(ex.getRequestURI().toString());
			ex.sendResponseHeaders(200, 2);
			ex.getResponseBody().write("{}".getBytes());
			ex.close();
		});
		server.start();
		try {
			new MacroService(null, null, "http://127.0.0.1:" + server.getAddress().getPort(), "k").get("901Y009/M/202509/202612/0?asOf=2026-12-19");
		} finally {
			server.stop(0);
		}
		assertEquals(List.of("/StatisticSearch/k/json/kr/1/1000/901Y009/M/202509/202612/0"), paths);
	}

	@Test
	@SuppressWarnings("unchecked")
	void 마감_뒤에_받았어도_공개된_값만_고르고_가용_시각은_마감_전이다() throws Exception {
		Map<String, String> rows = Map.of("KTB_3Y", "20261218:3.5 20261219:9.9", "CPI", "202511:100 202611:102 202612:109", "GDP_QOQ", "2026Q3:1.1 2026Q4:9");
		MacroService late = new MacroService(null, null, "", "") {
			@Override
			Raw fetch(Macro.Series s, LocalDate day) {
				var list = java.util.stream.Stream.of(rows.getOrDefault(s.key(), "").split(" ")).filter(r -> !r.isEmpty())
						.map(r -> Map.of("TIME", r.split(":")[0], "DATA_VALUE", r.split(":")[1])).toList();
				return new Raw(s.key(), tools.jackson.databind.json.JsonMapper.builder().build().valueToTree(Map.of("StatisticSearch", Map.of("row", list))),
						OffsetDateTime.parse("2027-03-01T10:00:00+09:00"));
			}
		};
		Map<String, Object> body = late.macro(OffsetDateTime.parse("2026-12-19T09:00:00+09:00"));
		var section = (Map<String, Object>) ((Map<String, Object>) body.get("sections")).get("macroIndicators");
		assertEquals(List.of("2026-12-18", "2026-11", "2026Q3"),
				((List<Map<String, Object>>) section.get("items")).stream().map(it -> it.get("period")).toList());
		var availability = ((List<Map<String, Object>>) body.get("sources")).stream().map(it -> (Map<String, Object>) it.get("availability")).toList();
		assertEquals(List.of("2026-12-19T00:00:00+09:00", "2026-12-07T00:00:00+09:00", "2026-11-01T00:00:00+09:00"),
				availability.stream().map(a -> a.get("availableBy")).toList());
		assertEquals(List.of("SOURCE_RECORD"), availability.stream().map(a -> a.get("method")).distinct().toList());
	}
}
