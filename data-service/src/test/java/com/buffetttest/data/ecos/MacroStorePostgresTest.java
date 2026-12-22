package com.buffetttest.data.ecos;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.InetSocketAddress;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.json.JsonMapper;

/** 새 발표 뒤에는 새 응답을 저장하고 이전 응답은 그대로 둔다 (A09-05, 결정 기록 53절). 임시 테이블만 쓴다 */
@EnabledIfEnvironmentVariable(named = "DATA_TEST_JDBC_URL", matches = ".+")
class MacroStorePostgresTest {

	@Test
	void 새_발표_뒤_새_응답을_저장하고_이전_응답은_남긴다() throws Exception {
		List<String> calls = new CopyOnWriteArrayList<>();
		HttpServer ecos = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		ecos.createContext("/", ex -> {
			calls.add(ex.getRequestURI().getPath());
			// 같은 주소인데 두 번째 호출부터는 3분기 값이 새로 발표됐다
			String third = calls.size() == 1 ? "" : ",{\"TIME\":\"2026Q3\",\"DATA_VALUE\":\"1.1\"}";
			byte[] body = ("{\"StatisticSearch\":{\"row\":[{\"TIME\":\"2026Q2\",\"DATA_VALUE\":\"0.7\"}" + third + "]}}").getBytes();
			ex.sendResponseHeaders(200, body.length);
			ex.getResponseBody().write(body);
			ex.close();
		});
		ecos.start();
		SingleConnectionDataSource db = new SingleConnectionDataSource(System.getenv("DATA_TEST_JDBC_URL"),
				System.getenv("DATA_TEST_DB_USER"), System.getenv("DATA_TEST_DB_PASSWORD"), true);
		try {
			JdbcClient jdbc = JdbcClient.create(db);
			jdbc.sql("CREATE TEMP TABLE ecos_raw (request TEXT PRIMARY KEY, body JSONB NOT NULL, fetched_at TIMESTAMPTZ NOT NULL DEFAULT now())").update();
			MacroService service = new MacroService(jdbc, JsonMapper.builder().build(), "http://127.0.0.1:" + ecos.getAddress().getPort(), "k");
			Macro.Series gdp = MacroTest.series("GDP_QOQ");
			LocalDate before = LocalDate.of(2026, 10, 24), after = LocalDate.of(2026, 11, 7);

			MacroService.Raw first = service.fetch(gdp, before);
			assertEquals(1, rows(first));
			assertEquals(2, rows(service.fetch(gdp, after)), "새 발표가 들어 있는 응답");
			assertEquals(2, jdbc.sql("SELECT count(*) FROM ecos_raw").query(Integer.class).single());

			// 지난 기준일로 다시 계산해도 그때 받은 응답을 쓰고 새로 부르지 않는다
			MacroService.Raw again = service.fetch(gdp, before);
			assertEquals(first.body(), again.body());
			assertEquals(first.fetchedAt().toInstant(), again.fetchedAt().toInstant());
			assertEquals(2, calls.size());
			assertEquals(calls.getFirst(), calls.getLast(), "ECOS에 보내는 주소는 같다");
		} finally {
			db.destroy();
			ecos.stop(0);
		}
	}

	private static int rows(MacroService.Raw raw) {
		return raw.body().path("StatisticSearch").path("row").size();
	}
}
