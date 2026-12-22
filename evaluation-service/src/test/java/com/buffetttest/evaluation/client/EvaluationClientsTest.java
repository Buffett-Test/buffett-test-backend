package com.buffetttest.evaluation.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.screening.ScreeningInput;
import com.buffetttest.evaluation.batch.EvaluationBatch.Condition;
import com.buffetttest.evaluation.batch.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.batch.EvaluationBatch.SelectionEntry;


@Timeout(10)
public class EvaluationClientsTest {

	private static final String AS_OF = "2026-12-19T09:00:00+09:00";
	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private final AtomicReference<JsonNode> request = new AtomicReference<>();
	private HttpServer server;
	private EvaluationClients clients;

	@BeforeEach
	void openLoopback() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.start();
		String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
		clients = new EvaluationClients(baseUrl, baseUrl);
	}

	@AfterEach
	void closeLoopback() {
		if (server != null) {
			server.stop(0);
		}
	}

	@Test
	void usesKstCollectionEvaluationAndPublicationTimes() {
		assertEquals(LocalDate.parse("2026-12-18"), WINDOW.requestedPriceDate());
		assertEquals(OffsetDateTime.parse(AS_OF), WINDOW.asOf());
		assertEquals(OffsetDateTime.parse("2026-12-20T09:00:00+09:00"), WINDOW.evaluationAt());
		assertEquals(OffsetDateTime.parse("2026-12-21T09:00:00+09:00"), WINDOW.publicationCutoff());
		assertThrows(IllegalArgumentException.class, () -> new WeeklyEvaluationWindow(LocalDate.parse("2026-12-19")));
	}

	@Test
	void preparesSnapshotsWithTheConfirmedTradingDayAndPreservesFailures() {
		stubPost("/v1/snapshots", 200, """
				{"asOf":"2026-12-19T00:00:00Z","snapshots":[{"companyId":"A","snapshotId":"SN-A","created":false}],
				 "failed":[{"companyId":"B","reason":"missing fixture"}]}
				""");

		Map<String, Object> result = clients.prepareSnapshots(WINDOW, WINDOW.requestedPriceDate(), List.of("A", "B"));

		assertEquals(AS_OF, request.get().path("asOf").asString());
		assertEquals("2026-12-18", request.get().path("priceDate").asString());
		assertEquals(JSON.readTree("[\"A\",\"B\"]"), request.get().path("companyIds"));
		assertEquals(List.of(Map.of("companyId", "B", "reason", "missing fixture")), result.get("failed"));
	}

	@Test
	void filtersSmallConditionsAndKeepsTheSuppliedSnapshot() {
		stubPost("/v1/small-evaluations", 202, """
				{"jobId":"small-job"}
				""");
		EvaluationBatch batch = batch(List.of(condition("global", "ALL"), condition("own", "A"), condition("other", "B")));
		Map<String, Object> snapshot = Map.of("schemaVersion", 2, "companyId", "A", "snapshotId", "SN-A",
				"asOf", AS_OF, "sections", Map.of());

		assertEquals("small-job", clients.submitSmall(batch, "A", "EV-A", "SN-A", snapshot, null));

		JsonNode body = request.get();
		assertEquals(JSON.valueToTree(snapshot), body.path("snapshot"));
		assertEquals("EV-A", body.path("evaluationId").asString());
		assertEquals(2, body.path("conditions").size());
		assertEquals("global", body.path("conditions").get(0).path("conditionId").asString());
		assertEquals("own", body.path("conditions").get(1).path("conditionId").asString());
	}

	@Test
	void theSmallRequestCarriesTheCompanyTypeAloneAndLeavesItOutWhenUnknown() {
		stubPost("/v1/small-evaluations", 202, """
				{"jobId":"small-job"}
				""");
		Map<String, Object> snapshot = Map.of("schemaVersion", 2, "companyId", "A", "snapshotId", "SN-A",
				"asOf", AS_OF, "sections", Map.of());

		clients.submitSmall(batch(List.of()), "A", "EV-A", "SN-A", snapshot, "CYCLICAL");
		// No flags, score, rank, perspective or last week's candidacy.
		assertEquals(JSON.readTree("{\"companyType\":\"CYCLICAL\"}"), request.get().path("screeningContext"));
		assertEquals(7, request.get().size());

		clients.submitSmall(batch(List.of()), "A", "EV-A", "SN-A", snapshot, null);
		assertEquals(6, request.get().size());
	}

	@Test
	void rejectsSmallInputWhenRequestedSnapshotOrCutoffDiffers() {
		EvaluationBatch batch = batch(List.of());
		Map<String, Object> snapshot = Map.of("companyId", "A", "snapshotId", "SN-A", "asOf", "2026-12-20T09:00+09:00");
		assertThrows(IllegalArgumentException.class, () -> clients.submitSmall(batch, "A", "EV-A", "SN-A", snapshot, null));
		assertThrows(IllegalArgumentException.class, () -> clients.submitSmall(batch, "A", "EV-A", "SN-other", snapshot, null));
	}

	@Test
	void keepsLargeEntryStatesAndWithholdsStaleOrUnverifiedDocuments() {
		stubPost("/v1/batch-selections", 202, """
				{"jobId":"large-job"}
				""");
		EvaluationBatch batch = batch(List.of(condition("shared", "ALL")));
		List<SelectionEntry> entries = List.of(
				new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED, smallDocument("A", "EV-A"), null),
				new SelectionEntry("B", "EV-B-new", "SN-B", RunStatus.COMPLETED, smallDocument("B", "EV-B-old"), null),
				new SelectionEntry("C", "EV-C", "SN-C", RunStatus.COMPLETED, null, "Unverified evidence"),
				new SelectionEntry("D", "EV-D", "SN-D", RunStatus.FAILED, null, null),
				new SelectionEntry("E", null, null, RunStatus.NOT_EVALUATED, null, null));

		assertEquals("large-job", clients.submitSelection(batch, "SEL-new", entries));

		JsonNode body = request.get();
		assertEquals("SEL-new", body.path("selectionId").asString());
		assertEquals("shared", body.path("conditions").get(0).path("conditionId").asString());
		JsonNode rows = body.path("entries");
		assertEquals(5, rows.size());
		assertEquals("EV-A", rows.get(0).path("evaluation").path("evaluationId").asString());
		assertEquals("COMPLETED", rows.get(1).path("runStatus").asString());
		assertEquals("EV-B-new", rows.get(1).path("expectedEvaluationId").asString());
		assertTrue(rows.get(1).path("evaluation").isNull());
		assertTrue(rows.get(1).path("reviewReason").isString());
		assertEquals("Unverified evidence", rows.get(2).path("reviewReason").asString());
		assertEquals("FAILED", rows.get(3).path("runStatus").asString());
		assertTrue(rows.get(3).path("evaluation").isNull());
		assertEquals("NOT_EVALUATED", rows.get(4).path("runStatus").asString());
		assertTrue(rows.get(4).path("evaluation").isNull());
	}

	@Test
	void rejectsDuplicateBatchConditionsAndCompanies() {
		assertThrows(IllegalArgumentException.class, () -> batch(List.of(condition("same", "ALL"), condition("same", "B"))));
		SelectionEntry entry = new SelectionEntry("A", null, null, RunStatus.NOT_EVALUATED, null, null);
		assertThrows(IllegalArgumentException.class, () -> clients.submitSelection(batch(List.of()), "SEL-new", List.of(entry, entry)));
	}

	@Test
	void requires202AtSubmissionAndTheSameJobIdAtLookup() {
		stubPost("/v1/batch-selections", 200, """
				{"jobId":"large-job"}
				""");
		server.createContext("/v1/jobs/large-job", exchange -> respond(exchange, 200, """
				{"jobId":"stale-job","status":"COMPLETED","result":{}}
				"""));

		SelectionEntry entry = new SelectionEntry("A", null, null, RunStatus.NOT_EVALUATED, null, null);
		assertThrows(IllegalStateException.class, () -> clients.submitSelection(batch(List.of()), "SEL-new", List.of(entry)));
		assertThrows(IllegalStateException.class, () -> clients.getJob("large-job"));
	}

	private static EvaluationBatch batch(List<Condition> conditions) {
		return new EvaluationBatch("2026-W51", WINDOW.asOf(), conditions);
	}

	private static Condition condition(String id, String target) {
		return new Condition(id, target, "fixture criterion", "fixture evidence");
	}

	private static Map<String, Object> smallDocument(String companyId, String evaluationId) {
		return Map.of("companyId", companyId, "evaluationId", evaluationId, "snapshotId", "SN-" + companyId,
				"meta", Map.of("contractVersion", 2, "batchId", "2026-W51", "asOf", AS_OF,
						"variant", "D0", "timeMode", "STRICT"));
	}

	@Test
	void requestsScreeningMetricsForTheFridayAndCutoffAndReadsTheHolidaySample() throws IOException {
		AtomicReference<String> query = new AtomicReference<>();
		String holiday = fixture("screening-metrics-holiday.json");
		server.createContext("/v1/screening-metrics", exchange -> {
			query.set(exchange.getRequestURI().getRawQuery());
			respond(exchange, 200, holiday);
		});
		var window = new WeeklyEvaluationWindow(LocalDate.parse("2026-09-27"));

		Map<String, Object> body = clients.screeningMetrics(window);

		// '+' in the offset must be percent-encoded or the server reads it as a space.
		assertTrue(query.get().endsWith("%2B09%3A00"), query.get());
		assertEquals("priceDate=20260925&asOf=2026-09-26T09:00:00+09:00", URI.create("?" + query.get()).getQuery());
		ScreeningInput input = ScreeningInput.from(body, window);
		assertEquals(LocalDate.parse("2026-09-23"), input.priceDate());
	}

	@Test
	void reportsTheDataServiceReasonWhenTheFridayCloseIsNotPublished() throws IOException {
		String notPublished = fixture("screening-metrics-not-published.json");
		server.createContext("/v1/screening-metrics", exchange -> respond(exchange, 409, notPublished));

		var ex = assertThrows(IllegalStateException.class, () -> clients.screeningMetrics(WINDOW));

		assertTrue(ex.getMessage().contains("HTTP 409"), ex.getMessage());
		assertTrue(ex.getMessage().contains("20261218"), ex.getMessage());
	}

	@Test
	void fetchesTheRelativeChartForTheSnapshotPriceDate() {
		AtomicReference<String> query = new AtomicReference<>();
		server.createContext("/v1/relative-chart", exchange -> {
			query.set(exchange.getRequestURI().getRawQuery());
			respond(exchange, 200, """
					{"baseline":"시장 평균","market":"KOSPI","sector":null,"from":"2025-12-05","to":"2026-12-03",
					 "points":[{"date":"2025-12-05","stock":1},{"date":"2026-12-03","stock":1.042}]}
					""");
		});

		Map<String, Object> chart = clients.relativeChart("0009K0", "20261203").orElseThrow();

		assertEquals("stockCode=0009K0&priceDate=20261203", query.get());
		assertEquals("시장 평균", chart.get("baseline"));
		assertEquals(2, ((List<?>) chart.get("points")).size());
	}

	@Test
	void aMissingRelativeChartIsLeftOutInsteadOfFailingTheReport() {
		// 404: not a current constituent, 422: no price on that day, 500: anything else on the data service.
		java.util.concurrent.atomic.AtomicInteger status = new java.util.concurrent.atomic.AtomicInteger();
		server.createContext("/v1/relative-chart", exchange -> respond(exchange, status.get(), "{\"message\":\"x\"}"));
		for (int code : new int[] {404, 422, 500}) {
			status.set(code);
			assertTrue(clients.relativeChart("005930", "20261203").isEmpty(), "HTTP " + code);
		}
		server.stop(0);
		server = null;
		assertTrue(clients.relativeChart("005930", "20261203").isEmpty(), "unreachable data service");
	}

	public static String fixture(String name) throws IOException {
		try (var in = EvaluationClientsTest.class.getResourceAsStream("/screening/" + name)) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	private void stubPost(String path, int status, String response) {
		server.createContext(path, exchange -> {
			if (!"POST".equals(exchange.getRequestMethod())) {
				respond(exchange, 405, "{}");
				return;
			}
			request.set(JSON.readTree(exchange.getRequestBody()));
			respond(exchange, status, response);
		});
	}

	private static void respond(HttpExchange exchange, int status, String response) throws IOException {
		byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
		try (exchange) {
			exchange.getResponseHeaders().set("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, bytes.length);
			exchange.getResponseBody().write(bytes);
		}
	}
}
