package com.buffetttest.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.core.type.TypeReference;

/**
 * B04-02: the Telegram answer decides whether the post may be on the channel. A loopback stub stands in for the Bot
 * API; nothing is sent to Telegram.
 */
@Timeout(20)
class TelegramClientTest {

	private static final String TOKEN = "123:fixture-token";

	private final AtomicReference<String> path = new AtomicReference<>();
	private final AtomicReference<String> body = new AtomicReference<>();
	private HttpServer server;
	private volatile int status;
	private volatile String answer;
	private volatile long delayMillis;

	@BeforeEach
	void startStub() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			path.set(exchange.getRequestURI().getPath());
			body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			if (delayMillis > 0) {
				try {
					Thread.sleep(delayMillis);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			}
			send(exchange, status, answer);
		});
		server.start();
	}

	@AfterEach
	void stopStub() {
		server.stop(0);
	}

	private TelegramClient client() {
		return new TelegramClient("http://127.0.0.1:" + server.getAddress().getPort(), TOKEN, Duration.ofSeconds(1));
	}

	@Test
	void aPostIsPlainTextWithoutLinkPreviewAndReturnsTheMessageId() {
		status = 200;
		answer = """
				{"ok":true,"result":{"message_id":42,"date":1766275203}}""";

		TelegramClient.Result result = client().send("-100123", "본문 https://example.invalid/r/x");

		assertEquals(new TelegramClient.Posted(42), result);
		assertEquals("/bot" + TOKEN + "/sendMessage", path.get());
		Map<String, Object> sent = PublicationMessageTest.JSON.readValue(body.get(), new TypeReference<>() {});
		assertEquals("-100123", sent.get("chat_id"));
		assertEquals("본문 https://example.invalid/r/x", sent.get("text"));
		assertEquals(Map.of("is_disabled", true), sent.get("link_preview_options"));
		assertNull(sent.get("parse_mode"));
	}

	@Test
	void requestTokenAndMembershipErrorsAreRejections() {
		for (int code : new int[] {400, 401, 403, 404}) {
			status = code;
			answer = "{\"ok\":false,\"error_code\":" + code + ",\"description\":\"fixture\"}";
			assertEquals(new TelegramClient.Rejected(code), client().send("-100123", "x"), String.valueOf(code));
		}
	}

	@Test
	void tooManyRequestsIsRetriedAfterTheGivenTime() {
		status = 429;
		answer = """
				{"ok":false,"error_code":429,"description":"Too Many Requests","parameters":{"retry_after":7}}""";
		assertEquals(new TelegramClient.Retry(Duration.ofSeconds(7)), client().send("-100123", "x"));
	}

	@Test
	void aServerErrorOrAnUnreadableAnswerMayHaveBeenPosted() {
		status = 502;
		answer = "bad gateway";
		assertInstanceOf(TelegramClient.Lost.class, client().send("-100123", "x"));
		status = 200;
		answer = "{\"ok\":true}";
		assertInstanceOf(TelegramClient.Lost.class, client().send("-100123", "x"));
	}

	@Test
	void aTimeoutAfterTheRequestWasSentMayHaveBeenPosted() {
		status = 200;
		answer = "{\"ok\":true,\"result\":{\"message_id\":1}}";
		delayMillis = 3000;
		assertInstanceOf(TelegramClient.Lost.class, client().send("-100123", "x"));
		assertTrue(body.get().contains("\"text\":\"x\""));
	}

	@Test
	void aRefusedConnectionWasNotSentAndIsRetried() throws IOException {
		int closedPort;
		try (ServerSocket socket = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
			closedPort = socket.getLocalPort();
		}
		TelegramClient refused = new TelegramClient("http://127.0.0.1:" + closedPort, TOKEN, Duration.ofSeconds(1));
		assertInstanceOf(TelegramClient.Retry.class, refused.send("-100123", "x"));
	}

	@Test
	void withoutATokenNothingIsSent() {
		assertFalse(new TelegramClient("http://127.0.0.1:1", "", Duration.ofSeconds(1)).configured());
		assertTrue(client().configured());
	}

	@Test
	void theTokenNeverAppearsInTheResultText() {
		status = 500;
		answer = "boom";
		assertFalse(client().send("-100123", "x").toString().contains("fixture-token"));
	}

	private static void send(HttpExchange exchange, int status, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}
}
