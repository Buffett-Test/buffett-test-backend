package com.buffetttest.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 데이터 서비스는 공개 API만, 평가 서비스는 리포트 조회만 밖에 연다(결정 기록 31절, KRX 약관 제11조②). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RoutesTest {

	static final AtomicReference<String> hit = new AtomicReference<>();
	static final HttpServer data = start();

	static HttpServer start() {
		try {
			HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			s.createContext("/", ex -> {
				hit.set(ex.getRequestURI().getPath());
				ex.sendResponseHeaders(200, -1);
				ex.close();
			});
			s.start();
			return s;
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	@DynamicPropertySource
	static void props(DynamicPropertyRegistry r) {
		r.add("DATA_URL", () -> "http://127.0.0.1:" + data.getAddress().getPort());
		r.add("EVALUATION_URL", () -> "http://127.0.0.1:" + data.getAddress().getPort());
	}

	@AfterAll
	static void stop() {
		data.stop(0);
	}

	@LocalServerPort
	int port;

	@BeforeEach
	void reset() {
		hit.set(null);
	}

	int get(String path) throws Exception {
		return HttpClient.newHttpClient()
				.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).build(),
						HttpResponse.BodyHandlers.discarding())
				.statusCode();
	}

	int post(String path) throws Exception {
		return HttpClient.newHttpClient()
				.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
						.POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding())
				.statusCode();
	}

	@Test
	void 리포트_조회는_평가_서비스로_넘긴다() throws Exception {
		assertEquals(200, get("/api/evaluation/v1/reports/token-123"));
		assertEquals("/v1/reports/token-123", hit.get());
	}

	@Test
	void 평가_서비스의_다른_API는_밖에서_닿지_않는다() throws Exception {
		assertEquals(404, post("/api/evaluation/v1/smoke/small/SN-fixture-005930"));
		assertEquals(404, get("/api/evaluation/actuator/health"));
		assertNull(hit.get());
	}

	@Test
	void 공개_API는_데이터_서비스로_넘긴다() throws Exception {
		assertEquals(200, get("/api/data/v1/public/companies"));
		assertEquals("/v1/public/companies", hit.get());
	}

	@Test
	void 관리자_API는_밖에서_닿지_않는다() throws Exception {
		assertEquals(404, get("/api/data/admin/public/ratios/refresh"));
		assertNull(hit.get());
	}

	@Test
	void 시세가_든_내부_API는_밖에서_닿지_않는다() throws Exception {
		assertEquals(404, get("/api/data/v1/elements?stockCode=005930"));
		assertEquals(404, get("/api/data/v1/relative-chart?stockCode=005930"));
		assertNull(hit.get());
	}
}
