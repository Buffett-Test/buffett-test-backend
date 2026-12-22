package com.buffetttest.data.outlook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

class OutlookSourceTest {

	static final Window W = new Window(OffsetDateTime.parse("2026-12-19T09:00:00+09:00"));
	static final JsonMapper JSON = JsonMapper.builder().build();
	static final String KEY = "s3cret";

	static List<OutlookSource> keyed(String key) {
		DataPortal portal = new DataPortal(key);
		return List.of(new OilPrices(JSON, key), new BusinessSurvey(JSON, "https://ecos.example/api", key), new PolicyNews(portal),
				new CustomsExports(portal, null));
	}

	static List<OutlookCall> calls(List<OutlookSource> sources) {
		return Stream.of("2차전지", "반도체").flatMap(s -> sources.stream().flatMap(source -> source.queries(Sector.of(s), W).stream()))
				.map(OutlookQuery::call).toList();
	}

	@Test
	void 인증키는_실제_주소에만_있고_요청_기록과_출처_주소에는_없다() {
		List<OutlookCall> calls = calls(keyed(KEY));
		assertEquals(14, calls.size());
		for (OutlookCall call : calls) {
			assertTrue(call.url().contains(KEY), call.request());
			assertFalse(call.url().contains("asOf="), call.request());
			assertFalse(call.request().contains(KEY), call.request());
			assertFalse(call.publicUrl().contains(KEY), call.request());
		}
	}

	@Test
	void 키가_없는_출처는_건너뛴다() {
		assertEquals(List.of(), calls(keyed("")));
		assertEquals(List.of(), new SecFilings(JSON, null, "").queries(Sector.of("반도체"), W));
	}

	@Test
	void 연결에_실패해도_인증키가_든_주소를_오류에_남기지_않는다() {
		OutlookCall call = OutlookCall.of("http://127.0.0.1:9/ECOS_KEY/json").url("http://127.0.0.1:9/" + KEY + "/json");
		Exception ex = assertThrows(IllegalStateException.class, () -> new OutlookArchive(null).get(call));
		assertEquals("연결 실패 http://127.0.0.1:9/ECOS_KEY/json", ex.getMessage());
	}

	@Test
	void 공공데이터포털은_200으로_온_오류를_보관하지_않는다() {
		OutlookCall call = new DataPortal(KEY).call("/x", "");
		call.check().accept("<response><resultCode>00</resultCode></response>");
		assertThrows(IllegalStateException.class,
				() -> call.check().accept("<response><resultCode>30</resultCode><resultMsg>KEY ERROR</resultMsg></response>"));
	}

	@Test
	void 표에_있는_10일_수출_품목은_모두_관세청_응답_열에_있다() {
		String zero = "<r><item><priodMon>202612</priodMon><priodDt>01~10</priodDt>" + java.util.stream.IntStream.rangeClosed(1, 10)
				.mapToObj(i -> String.format("<itemUsdAmt%02d>1</itemUsdAmt%02d>", i, i)).reduce("", String::concat) + "</item></r>";
		for (String name : Sector.names()) {
			List<String> items = Sector.of(name).tenDayExports();
			assertEquals(items.size(), CustomsExports.tenDayExports(zero, items, W).size(), name);
		}
	}

	@Test
	void 출처_순서는_스냅샷_해시에_들어가므로_바꾸지_않는다() {
		SectorOutlookService service = new SectorOutlookService(null, JSON, "a", "b", "c", "d", "e");
		assertEquals(List.of(FederalRegister.class, DefenseNews.class, SecFilings.class, OilPrices.class, BusinessSurvey.class, PolicyNews.class,
				CustomsExports.class), service.sources.stream().map(Object::getClass).toList());
	}
}
