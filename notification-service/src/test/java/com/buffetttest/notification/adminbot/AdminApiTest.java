package com.buffetttest.notification.adminbot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * B08-02: the admin chat calls the admin APIs (backend #50) over HTTP, once each. A loopback stub stands in for the
 * evaluation and notification services.
 */
@Timeout(20)
class AdminApiTest {

	private final List<String> requests = new CopyOnWriteArrayList<>();
	private HttpServer server;
	private volatile int status = 200;
	private volatile String answer = "{}";
	private volatile long delayMillis;

	@BeforeEach
	void startStub() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + (body.isEmpty() ? "" : " " + body));
			if (delayMillis > 0) {
				try {
					Thread.sleep(delayMillis);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			}
			byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		server.start();
	}

	@AfterEach
	void stopStub() {
		server.stop(0);
	}

	private AdminApi api() {
		String url = "http://127.0.0.1:" + server.getAddress().getPort();
		return new AdminApi(url, url, Duration.ofSeconds(1));
	}

	@Test
	void eachCommandCallsItsRouteOnce() {
		AdminApi api = api();
		LocalDate sunday = LocalDate.parse("2026-12-20");
		answer = """
				{"batchId":"2026-W51"}""";

		assertEquals(new AdminApi.Ok(Map.of("batchId", "2026-W51")), api.status(sunday));
		api.recover(sunday);
		api.revoke("RPT-1", "유출 의심");
		api.publication("SEL-1");
		api.resend("SEL-1", false);
		api.resend("SEL-2", true);

		assertEquals(List.of("GET /admin/weekly/status?sunday=2026-12-20",
				"POST /admin/weekly/recover?sunday=2026-12-20",
				"POST /admin/reports/RPT-1/revoke {\"reason\":\"유출 의심\"}",
				"GET /v1/publications/SEL-1",
				"POST /admin/publications/SEL-1/resend {}",
				"POST /admin/publications/SEL-2/resend {\"confirmedNotPosted\":true}"), requests);
	}

	@Test
	void anErrorAnswerKeepsItsCode() {
		status = 409;
		answer = """
				{"error":"ALREADY_DECIDED"}""";
		assertEquals(new AdminApi.Failed(409, "ALREADY_DECIDED"), api().recover(LocalDate.parse("2026-12-20")));

		status = 503;
		answer = "unavailable";
		assertEquals(new AdminApi.Failed(503, null), api().status(LocalDate.parse("2026-12-20")));
		assertEquals(2, requests.size());
	}

	@Test
	void aRefusedConnectionWasNotSentAndAMissingAnswerIsUnknown() throws IOException {
		int closedPort;
		try (ServerSocket socket = new ServerSocket(0)) {
			closedPort = socket.getLocalPort();
		}
		AdminApi closed = new AdminApi("http://127.0.0.1:" + closedPort, "http://127.0.0.1:" + closedPort,
				Duration.ofSeconds(1));
		assertInstanceOf(AdminApi.NotSent.class, closed.recover(LocalDate.parse("2026-12-20")));

		delayMillis = 2500;
		assertInstanceOf(AdminApi.NoAnswer.class, api().resend("SEL-1", false));
		assertEquals(1, requests.size());
	}

	@Test
	void evaluateWaitsLongerThanTheOtherCallsForItsScreening() {
		String url = "http://127.0.0.1:" + server.getAddress().getPort();
		AdminApi api = new AdminApi(url, url, Duration.ofSeconds(1), Duration.ofSeconds(5));
		LocalDate sunday = LocalDate.parse("2026-12-20");
		delayMillis = 2000;

		assertInstanceOf(AdminApi.Ok.class, api.evaluate(sunday));
		assertInstanceOf(AdminApi.NoAnswer.class, api.status(sunday));
	}

	@Test
	@ExtendWith(OutputCaptureExtension.class)
	void anUnansweredCallIsLoggedWithItsRequest(CapturedOutput output) {
		String url = "http://127.0.0.1:" + server.getAddress().getPort();
		AdminApi api = new AdminApi(url, url, Duration.ofSeconds(1), Duration.ofSeconds(1));
		delayMillis = 2000;

		assertInstanceOf(AdminApi.NoAnswer.class, api.status(LocalDate.parse("2026-12-20")));
		assertTrue(output.getOut().contains("Admin API gave no answer"), output.getOut());
		assertTrue(output.getOut().contains("/admin/weekly/status"), output.getOut());
	}
}
