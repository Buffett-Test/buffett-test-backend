package com.buffetttest.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import com.buffetttest.evaluation.EvaluationBatch.RunStatus;
import com.buffetttest.evaluation.EvaluationBatch.SelectionEntry;
import com.buffetttest.evaluation.EvaluationBatchStore.TerminalResult;

/**
 * B04 across both services: the Monday 09:00 decision is handed to a running notification-service, which posts to a
 * loopback stand-in for the Telegram Bot API that this test serves (nothing reaches Telegram).
 *
 * <p>Start notification-service first with {@code TELEGRAM_API_URL=http://127.0.0.1:<B04_FAKE_TELEGRAM_PORT>},
 * {@code TELEGRAM_BOT_TOKEN=fake-token}, {@code TELEGRAM_CHANNEL_ID=@b04-fake-channel},
 * {@code TELEGRAM_ADMIN_CHAT_ID=b04-fake-admin} and its datasource on the isolated test database, then set
 * {@code B04_NOTIFICATION_URL} and {@code B04_FAKE_TELEGRAM_PORT} for this test.
 */
@Timeout(120)
@EnabledIfEnvironmentVariable(named = "B04_NOTIFICATION_URL", matches = ".+")
class PublicationHandOverLiveTest {

	private static final String CHANNEL = "@b04-fake-channel";
	private static final String ADMIN = "b04-fake-admin";
	private static final String COMPANY = "가나전자";
	private static final String NOTICE = "이 정보는 공개 자료를 바탕으로 한 참고용 분석이며, 투자 권유가 아닙니다. "
			+ "투자 판단과 그 결과의 책임은 본인에게 있으며, 원금 손실이 발생할 수 있습니다.";
	private static final Duration WAIT = Duration.ofSeconds(30);
	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final HttpClient HTTP = HttpClient.newHttpClient();
	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
	private static final EvaluationBatch BATCH = new EvaluationBatch("2026-W51", WINDOW.asOf(), List.of());
	private static final OffsetDateTime T0 = OffsetDateTime.parse("2026-12-20T12:00:00+09:00");
	private static final OffsetDateTime CUTOFF = WINDOW.publicationCutoff();
	private static final Map<String, Object> META = Map.of("contractVersion", 2, "batchId", "2026-W51",
			"asOf", "2026-12-19T09:00:00+09:00", "variant", "D0", "timeMode", "STRICT");

	private static HttpServer telegram;
	/** Every sendMessage body the stand-in received, in order. */
	private static final List<Map<String, Object>> sent = Collections.synchronizedList(new ArrayList<>());
	/** Next answers to channel posts: "200" (posted) or "500" (no usable answer); admin chat posts always succeed. */
	private static final List<String> channelAnswers = Collections.synchronizedList(new ArrayList<>());

	private final String notificationUrl = requiredEnvironment("B04_NOTIFICATION_URL").replaceAll("/+$", "");
	private Flyway flyway;
	private boolean migrated;
	private TransactionTemplate transaction;
	private EvaluationBatchStore store;
	private PublicationRecords records;
	private ReportService reports;
	private WeeklyPublication publication;
	private final AtomicReference<Instant> now = new AtomicReference<>(CUTOFF.toInstant());

	@BeforeAll
	static void startTelegram() throws IOException {
		int port = Integer.parseInt(requiredEnvironment("B04_FAKE_TELEGRAM_PORT"));
		telegram = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
		telegram.createContext("/", exchange -> {
			if (!exchange.getRequestURI().getPath().endsWith("/sendMessage")) {
				send(exchange, 404, "{\"ok\":false}");
				return;
			}
			Map<String, Object> body = JSON.readValue(exchange.getRequestBody().readAllBytes(),
					new TypeReference<Map<String, Object>>() {});
			sent.add(body);
			String answer = CHANNEL.equals(body.get("chat_id")) && !channelAnswers.isEmpty() ? channelAnswers.remove(0) : "200";
			if ("500".equals(answer)) {
				send(exchange, 500, "{\"ok\":false}");
			} else {
				send(exchange, 200, "{\"ok\":true,\"result\":{\"message_id\":" + sent.size() + "}}");
			}
		});
		telegram.start();
	}

	@AfterAll
	static void stopTelegram() {
		if (telegram != null) {
			telegram.stop(0);
		}
	}

	@BeforeEach
	void setUp() {
		String url = requiredEnvironment("B02_TEST_JDBC_URL");
		URI target = URI.create(url.substring("jdbc:".length()));
		if (!url.startsWith("jdbc:postgresql://") || !"127.0.0.1".equals(target.getHost()) || target.getPort() <= 5432
				|| !"/buffett_b02_test".equals(target.getPath())) {
			throw new IllegalArgumentException("Use the isolated buffett_b02_test database on a dedicated loopback port");
		}
		String user = requiredEnvironment("B02_TEST_JDBC_USER");
		String password = requiredEnvironment("B02_TEST_JDBC_PASSWORD");
		String schema = "b04_" + UUID.randomUUID().toString().replace("-", "");
		flyway = Flyway.configure().dataSource(url, user, password)
				.schemas(schema).defaultSchema(schema).cleanDisabled(false).load();
		flyway.migrate();
		migrated = true;
		DriverManagerDataSource dataSource = new DriverManagerDataSource(url + "?currentSchema=" + schema, user, password);
		JdbcClient jdbc = JdbcClient.create(dataSource);
		transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
		store = new EvaluationBatchStore(jdbc, JSON);
		records = new PublicationRecords(jdbc, JSON);
		Clock clock = new Clock() {
			public ZoneId getZone() { return ZoneOffset.UTC; }
			public Clock withZone(ZoneId zone) { return this; }
			public Instant instant() { return now.get(); }
		};
		var clients = org.mockito.Mockito.mock(EvaluationClients.class);
		org.mockito.Mockito.when(clients.getSnapshot(org.mockito.ArgumentMatchers.anyString()))
				.thenReturn(Map.of("snapshotId", "SN-A", "sources", List.of()));
		reports = new ReportService(store, new ReportStore(jdbc, JSON), clients, new ReportTokens(ReportTest.KEY),
				"https://buffett.example", clock);
		// As the weekly screening stages it: the screening record carries the company name the post shows.
		transaction.executeWithoutResult(status -> store.stageWeeklyPlan(
				new WeeklyEvaluationPlan(BATCH, WINDOW, LocalDate.parse("2026-12-17"), List.of("A")),
				Map.of("selected", List.of(Map.of("companyId", "A", "name", COMPANY)))));
		publication = new WeeklyPublication(store, records, reports, new NotificationClient(notificationUrl), clock);
		sent.clear();
		channelAnswers.clear();
	}

	@AfterEach
	void tearDown() {
		if (migrated) {
			flyway.clean();
		}
	}

	@Test
	void candidatesArePostedOnceWithTheReportLinkAndTheNotice() throws Exception {
		String selectionId = recordSelection("FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()));

		publication.run(CUTOFF.toInstant());

		Map<String, Object> posted = awaitSent(body -> CHANNEL.equals(body.get("chat_id")));
		String reportUrl = (String) records.find(BATCH.batchId()).orElseThrow().request().get("reportUrl");
		String text = (String) posted.get("text");
		assertTrue(text.startsWith("이번 주 관찰 후보 (2026-12-19 기준)"), text);
		assertTrue(text.contains("1. " + COMPANY + "\n한 줄 요약"), text);
		assertTrue(text.contains("리포트: " + reportUrl), text);
		assertTrue(text.endsWith(NOTICE), text);
		assertEquals(Map.of("is_disabled", true), posted.get("link_preview_options"));
		assertFalse(posted.containsKey("parse_mode"));
		Map<String, Object> status = awaitStatus(selectionId, "POSTED");
		assertEquals(1, status.get("attempts"));
		assertNotNull(status.get("postedAt"));
		assertNotNull(records.find(BATCH.batchId()).orElseThrow().deliveredAt());

		now.set(CUTOFF.plusMinutes(5).toInstant());
		publication.run(now.get());
		assertEquals(202, post(records.find(BATCH.batchId()).orElseThrow().request()).statusCode(),
				"the same request again answers with the existing record");
		Thread.sleep(5000);
		assertEquals(1, sent.size(), "one post per selection: " + sent);
		assertEquals("POSTED", status(selectionId).get("status"));
	}

	@Test
	void aNormalZeroWeekIsAnnouncedWithoutALink() throws Exception {
		String selectionId = recordSelection("FULL", "NO_CANDIDATES_AMONG_COMPARED",
				new SelectionVerification.Verification(false, true, List.of()));

		publication.run(CUTOFF.toInstant());

		String text = (String) awaitSent(body -> CHANNEL.equals(body.get("chat_id"))).get("text");
		assertTrue(text.startsWith("이번 주 신규 관찰 후보 없음 (2026-12-19 기준)"), text);
		assertFalse(text.contains("http"), text);
		assertTrue(text.endsWith(NOTICE), text);
		awaitStatus(selectionId, "POSTED");
	}

	@Test
	void aHeldWeekReachesOnlyTheAdminChat() throws Exception {
		String selectionId = recordSelection("PARTIAL", "SELECTED",
				new SelectionVerification.Verification(false, false, List.of("Large 집계가 기업별 판정과 다름")));

		publication.run(CUTOFF.toInstant());

		String text = (String) awaitSent(body -> ADMIN.equals(body.get("chat_id"))).get("text");
		assertTrue(text.startsWith("[관리자 알림] PUBLICATION_HELD"), text);
		assertTrue(text.contains(selectionId) && text.contains("NOT_PUBLISHABLE"), text);
		assertFalse(text.contains("http"), text);
		assertTrue(text.endsWith(NOTICE), text);
		Thread.sleep(5000);
		assertTrue(sent.stream().noneMatch(body -> CHANNEL.equals(body.get("chat_id"))), "nothing in the channel: " + sent);
		assertEquals(404, get(selectionId).statusCode(), "no publication request for a held week");
	}

	@Test
	void aLostTelegramAnswerIsUnknownAlertedAndNeverPostedAgain() throws Exception {
		channelAnswers.add("500");
		String selectionId = recordSelection("FULL", "SELECTED", new SelectionVerification.Verification(true, false, List.of()));

		publication.run(CUTOFF.toInstant());

		Map<String, Object> status = awaitStatus(selectionId, "UNKNOWN");
		assertEquals("TELEGRAM_RESPONSE_LOST", ((Map<?, ?>) status.get("error")).get("code"));
		String alert = (String) awaitSent(body -> ADMIN.equals(body.get("chat_id"))).get("text");
		assertTrue(alert.startsWith("[관리자 알림] TELEGRAM_UNKNOWN") && alert.contains(selectionId), alert);
		assertFalse(alert.contains("http"), alert);

		now.set(CUTOFF.plusMinutes(5).toInstant());
		publication.run(now.get());
		assertEquals(202, post(records.find(BATCH.batchId()).orElseThrow().request()).statusCode());
		Thread.sleep(5000);
		assertEquals(1, sent.stream().filter(body -> CHANNEL.equals(body.get("chat_id"))).count(),
				"an unknown post is not sent again: " + sent);
		assertEquals("UNKNOWN", status(selectionId).get("status"));
	}

	// --- helpers ---

	private Map<String, Object> awaitSent(Predicate<Map<String, Object>> match) throws InterruptedException {
		Instant deadline = Instant.now().plus(WAIT);
		while (Instant.now().isBefore(deadline)) {
			synchronized (sent) {
				for (Map<String, Object> body : sent) {
					if (match.test(body)) {
						return body;
					}
				}
			}
			Thread.sleep(200);
		}
		throw new AssertionError("nothing matching reached the Telegram stand-in: " + sent);
	}

	private Map<String, Object> awaitStatus(String selectionId, String expected) throws Exception {
		Instant deadline = Instant.now().plus(WAIT);
		Map<String, Object> status = Map.of();
		while (Instant.now().isBefore(deadline)) {
			status = status(selectionId);
			if (expected.equals(status.get("status"))) {
				return status;
			}
			Thread.sleep(200);
		}
		throw new AssertionError(selectionId + " did not become " + expected + ": " + status);
	}

	private Map<String, Object> status(String selectionId) throws Exception {
		HttpResponse<String> response = get(selectionId);
		assertEquals(200, response.statusCode(), response.body());
		return JSON.readValue(response.body(), new TypeReference<Map<String, Object>>() {});
	}

	private HttpResponse<String> get(String selectionId) throws Exception {
		return HTTP.send(HttpRequest.newBuilder(URI.create(notificationUrl + "/v1/publications/" + selectionId)).GET().build(),
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
	}

	private HttpResponse<String> post(Map<String, Object> request) throws Exception {
		return HTTP.send(HttpRequest.newBuilder(URI.create(notificationUrl + "/v1/publications"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(request), StandardCharsets.UTF_8)).build(),
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
	}

	/** Records a finished selection with an ID unique across runs: the notification-service keeps its records. */
	private String recordSelection(String completion, String batchResult, SelectionVerification.Verification verification) {
		String selectionId = "SEL-" + UUID.randomUUID();
		transaction.executeWithoutResult(status -> store.pinSmall(BATCH.batchId(), "A", "SN-A", "EV-A"));
		store.saveSmallJob("EV-A", "JOB-A");
		Map<String, Object> document = Map.of("meta", META, "companyId", "A", "evaluationId", "EV-A", "snapshotId", "SN-A",
				"comparability", Map.of("status", "COMPARABLE", "timeStatus", "VERIFIED", "reason", "fixture"));
		store.recordSmallResult("EV-A", new TerminalResult("COMPLETED", document, null, T0), null);
		transaction.executeWithoutResult(status -> store.beginSelection(BATCH.batchId(), null, selectionId,
				BATCH.selectionRequest(selectionId, List.of(new SelectionEntry("A", "EV-A", "SN-A", RunStatus.COMPLETED,
						document, null))), T0));
		store.saveSelectionJob(BATCH.batchId(), selectionId, "JOB-" + selectionId);
		store.recordSelectionResult(BATCH.batchId(), selectionId,
				new TerminalResult("COMPLETED", largeResult(selectionId, completion, batchResult), null, T0.plusHours(1)),
				verification);
		return selectionId;
	}

	private static Map<String, Object> largeResult(String selectionId, String completion, String batchResult) {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("meta", META);
		result.put("selectionId", selectionId);
		result.put("completion", completion);
		result.put("batchResult", batchResult);
		boolean selected = "SELECTED".equals(batchResult);
		result.put("verdicts", List.of(Map.of("companyId", "A", "evaluationId", "EV-A",
				"verdict", selected ? "CANDIDATE" : "NOT_APPLICABLE", "reason", "fixture")));
		result.put("notCompared", List.of());
		result.put("candidates", selected ? List.of(Map.of("companyId", "A", "evaluationId", "EV-A",
				"selectionReason", "근거 [A/E01]", "shareSummary", "한 줄 요약")) : List.of());
		return result;
	}

	private static void send(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	private static String requiredEnvironment(String key) {
		String value = System.getenv(key);
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(key + " is required for the cross-service publication test");
		}
		return value;
	}
}
