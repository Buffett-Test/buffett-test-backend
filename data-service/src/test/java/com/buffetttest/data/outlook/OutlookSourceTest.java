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

	static OutlookQuery query(String kind, String request) {
		List<OutlookSource> all = new java.util.ArrayList<>(keyed(KEY));
		all.addAll(List.of(new FederalRegister(JSON), new DefenseNews(), new SecFilings(JSON, null, "agent")));
		return Sector.names().stream().flatMap(name -> all.stream().flatMap(source -> source.queries(Sector.of(name), W).stream()))
				.filter(q -> q.kind().equals(kind) && q.call().request().contains(request)).findFirst().orElseThrow();
	}

	static String availableBy(String kind, String request, String... publishedAt) {
		return query(kind, request).availableBy(Stream.of(publishedAt).map(at -> OutlookItems.item(kind, "제목", null, at, "url")).toList());
	}

	/** 66번 이슈 기준: 받은 시각이 아니라 공개된 시각. 항목이 여럿이면 가장 늦은 것 */
	@Test
	void 가용_시각은_자료마다_공개되는_때다() {
		assertEquals("2026-12-19T00:00:00+09:00", availableBy("US_FEDERAL_REGISTER", "", "2026-12-15", "2026-12-18", "2026-12-16"));
		assertEquals("2026-12-19T06:30:00+09:00", availableBy("SEC_FILING", "", "2026-12-19T06:30:00+09:00", "2026-12-17T21:00:00+09:00"));
		assertEquals("2026-12-18T23:10:00+09:00", availableBy("US_DOD_NEWS", "", "2026-12-18T23:10:00+09:00"));
		assertEquals("2026-12-18T10:00:00+09:00", availableBy("KR_POLICY_NEWS", "", "2026-12-18T10:00:00+09:00"));
		assertEquals("2026-12-01T00:00:00+09:00", availableBy("ECOS_BSI", "", "2026-11-30"));
		assertEquals("2026-12-16T00:00:00+09:00", availableBy("KR_CUSTOMS_EXPORT", "getItemtradeList", "2026-12-15"));
		// 두 자료의 publishedAt은 공개일이 아니라 대상 기간의 끝이다
		assertEquals("2026-12-13T00:00:00+09:00", availableBy("KR_CUSTOMS_EXPORT", "getPrlstMmUtPrviExpAcrs", "2026-12-10"));
		assertEquals("2026-12-19T00:00:00+09:00", availableBy("EIA_PRICE", "", "2026-12-11"));
	}

	/** 고르는 규칙과 가용 시각이 어긋나면 고른 자료를 평가 서비스가 버린다 */
	@Test
	void 주기_자료는_마감_직전에_공개된_것도_마감을_넘지_않는다() {
		for (java.time.LocalDate day = java.time.LocalDate.of(2026, 12, 1); day.isBefore(java.time.LocalDate.of(2027, 3, 1)); day = day.plusDays(1)) {
			Window w = new Window(day.atTime(9, 0).atOffset(Window.KST));
			StringBuilder periods = new StringBuilder("<r>");
			for (java.time.LocalDate end = day.minusDays(40); !end.isAfter(day); end = end.plusDays(1)) {
				if (end.getDayOfMonth() == 10 || end.getDayOfMonth() == 20 || end.getDayOfMonth() == end.lengthOfMonth()) {
					periods.append(String.format("<item><priodMon>%s</priodMon><priodDt>01~%02d</priodDt><itemUsdAmt01>1</itemUsdAmt01></item>",
							end.toString().substring(0, 7).replace("-", ""), end.getDayOfMonth()));
				}
			}
			String customs = query("KR_CUSTOMS_EXPORT", "getPrlstMmUtPrviExpAcrs").availableBy(CustomsExports.tenDayExports(periods + "</r>", List.of("반도체"), w));
			String oil = query("EIA_PRICE", "").availableBy(OilPrices.oil(oilBody(day), w));
			for (String at : List.of(customs, oil)) {
				assertFalse(OffsetDateTime.parse(at).isAfter(w.asOf()), day + " " + at);
				assertTrue(OffsetDateTime.parse(at).isAfter(w.asOf().minusDays(13)), day + " 최신 값이 아님 " + at);
			}
		}
	}

	/** 마감일까지 날마다 값이 있는 응답: 고르는 규칙의 경계를 본다 */
	private static tools.jackson.databind.JsonNode oilBody(java.time.LocalDate day) {
		List<java.util.Map<String, String>> data = new java.util.ArrayList<>();
		for (int i = 0; i < 20; i++) {
			data.add(java.util.Map.of("period", day.minusDays(i).toString(), "series", "RWTC", "value", "70"));
		}
		return JSON.valueToTree(java.util.Map.of("response", java.util.Map.of("data", data)));
	}

	@Test
	@SuppressWarnings("unchecked")
	void 마감_뒤에_받았어도_가용_시각은_공개된_때이고_마감_뒤_자료는_없다() {
		OutlookArchive late = new OutlookArchive(null) {
			@Override
			Raw fetch(OutlookCall call) {
				if (!call.request().contains("PRESDOCU")) {
					throw new IllegalStateException("이 테스트에서 쓰지 않음");
				}
				return new Raw("""
						{"results":[{"publication_date":"2026-12-19","title":"After"},{"publication_date":"2026-12-17","title":"Before"}]}""",
						OffsetDateTime.parse("2026-12-25T10:00:00+09:00"));
			}
		};
		var body = new SectorOutlookService(late, JSON, "", "", "", "", "").outlook(null, W.asOf());
		var section = (java.util.Map<String, Object>) ((java.util.Map<String, Object>) body.get("sections")).get("sectorOutlook");
		assertEquals(List.of("Before"), ((List<java.util.Map<String, Object>>) section.get("items")).stream().map(it -> it.get("title")).toList());
		var source = ((List<java.util.Map<String, Object>>) body.get("sources")).getFirst();
		var availability = (java.util.Map<String, Object>) source.get("availability");
		assertEquals("2026-12-18T00:00:00+09:00", availability.get("availableBy"));
		assertEquals("SOURCE_RECORD", availability.get("method"));
	}

	@Test
	void 출처_순서는_스냅샷_해시에_들어가므로_바꾸지_않는다() {
		SectorOutlookService service = new SectorOutlookService(null, JSON, "a", "b", "c", "d", "e");
		assertEquals(List.of(FederalRegister.class, DefenseNews.class, SecFilings.class, OilPrices.class, BusinessSurvey.class, PolicyNews.class,
				CustomsExports.class), service.sources.stream().map(Object::getClass).toList());
	}
}
