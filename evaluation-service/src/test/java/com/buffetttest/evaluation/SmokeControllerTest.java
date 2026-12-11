package com.buffetttest.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.web.client.HttpClientErrorException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Timeout(10)
class SmokeControllerTest {

	private static final String SNAPSHOT_ID = "SN-fixture-005930";
	private static final String AS_OF = "2026-12-19T09:00:00+09:00";
	private static final String SNAPSHOT = """
			{"schemaVersion":1,"snapshotId":"SN-fixture-005930","companyId":"005930",
			 "asOf":"2026-12-19T09:00:00+09:00","sections":{}}
			""";
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final AtomicReference<String> submitted = new AtomicReference<>();
	private final AtomicInteger submissions = new AtomicInteger();
	private final AtomicInteger polls = new AtomicInteger();
	private HttpServer server;
	private SmokeController controller;

	@BeforeEach
	void startStubs() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/v1/snapshots/" + SNAPSHOT_ID, exchange -> send(exchange, 200, SNAPSHOT));
		server.createContext("/v1/small-evaluations", exchange -> {
			submissions.incrementAndGet();
			if (!"POST".equals(exchange.getRequestMethod())) {
				send(exchange, 405, "{}");
				return;
			}
			submitted.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			send(exchange, 202, """
					{"jobId":"job-fixture"}
					""");
		});
		server.start();
		String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
		controller = new SmokeController(new EvaluationClients(baseUrl, baseUrl));
	}

	@AfterEach
	void stopStubs() {
		if (server != null) {
			server.stop(0);
		}
	}

	@Test
	void submitsFixedSnapshotAndReturnsCompletedJob() throws InterruptedException {
		server.createContext("/v1/jobs/job-fixture", exchange -> {
			if (polls.incrementAndGet() == 1) {
				send(exchange, 200, """
						{"jobId":"job-fixture","status":"QUEUED"}
						""");
			} else {
				send(exchange, 200, """
						{"jobId":"job-fixture","status":"COMPLETED","result":{"companyId":"005930"}}
						""");
			}
		});

		Map<String, Object> job = controller.small(SNAPSHOT_ID);

		assertEquals("job-fixture", job.get("jobId"));
		assertEquals("COMPLETED", job.get("status"));
		assertEquals(Map.of("companyId", "005930"), job.get("result"));
		assertEquals(1, submissions.get());
		assertEquals(2, polls.get());
		assertNotNull(submitted.get());
		JsonNode request = JSON.readTree(submitted.get());
		assertEquals(SNAPSHOT_ID, request.path("snapshotId").asString());
		assertEquals("EV-smoke-" + SNAPSHOT_ID, request.path("evaluationId").asString());
		assertEquals("005930", request.path("companyId").asString());
		assertEquals(JSON.readTree(SNAPSHOT), request.path("snapshot"));
		assertEquals(JSON.readTree("[]"), request.path("conditions"));
		assertEquals(2, request.path("meta").path("contractVersion").asInt());
		assertEquals(AS_OF, request.path("meta").path("asOf").asString());
		assertEquals("D0", request.path("meta").path("variant").asString());
		assertEquals("STRICT", request.path("meta").path("timeMode").asString());
	}

	@Test
	void returnsTerminalWorkerErrorWithoutResubmitting() throws InterruptedException {
		server.createContext("/v1/jobs/job-fixture", exchange -> {
			polls.incrementAndGet();
			send(exchange, 200, """
					{"jobId":"job-fixture","status":"FAILED","error":{"code":"LLM_RESULT_LOST"}}
					""");
		});

		Map<String, Object> job = controller.small(SNAPSHOT_ID);

		assertEquals("FAILED", job.get("status"));
		assertEquals(Map.of("code", "LLM_RESULT_LOST"), job.get("error"));
		assertEquals(1, submissions.get());
		assertEquals(1, polls.get());
	}

	@Test
	void doesNotSubmitWhenSnapshotLookupReturnsNotFound() {
		assertThrows(HttpClientErrorException.NotFound.class, () -> controller.small("SN-missing"));
		assertEquals(0, submissions.get());
	}

	private static void send(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		try (exchange) {
			exchange.getResponseHeaders().set("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, bytes.length);
			exchange.getResponseBody().write(bytes);
		}
	}
}
