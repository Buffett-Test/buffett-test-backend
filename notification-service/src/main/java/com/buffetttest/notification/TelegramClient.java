package com.buffetttest.notification;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Telegram Bot API {@code sendMessage}, judged by "may the message be on the chat?" (decision record §30 "텔레그램 결과
 * 판정"). Plain text, link preview off. The bot token is part of the request path only: it is never logged or put in a
 * result.
 */
@Component
class TelegramClient {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** The result of one call. */
	sealed interface Result permits Posted, Rejected, Retry, Lost {}

	/** {@code 200 ok:true}. */
	record Posted(long messageId) implements Result {}

	/** {@code 4xx} other than 429: certainly not posted, not worth retrying. */
	record Rejected(int httpStatus) implements Result {}

	/** {@code 429} or a connection that failed before the request was sent: certainly not posted. */
	record Retry(Duration after) implements Result {}

	/** {@code 5xx}, an unreadable answer, or a timeout or cut after the request was sent: may have been posted. */
	record Lost(String reason) implements Result {}

	private final String apiUrl;
	private final String token;
	private final Duration timeout;
	private final HttpClient http;

	@Autowired
	TelegramClient(@Value("${telegram.api-url:https://api.telegram.org}") String apiUrl,
			@Value("${telegram.bot-token:}") String token) {
		this(apiUrl, token, Duration.ofSeconds(15));
	}

	TelegramClient(String apiUrl, String token, Duration timeout) {
		this.apiUrl = apiUrl.replaceAll("/+$", "");
		this.token = token == null ? "" : token.trim();
		this.timeout = timeout;
		this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5))
				.build();
	}

	boolean configured() {
		return !token.isEmpty();
	}

	Result send(String chatId, String text) {
		if (!configured()) {
			throw new IllegalStateException("Telegram bot token is not configured");
		}
		Map<String, Object> body = Map.of("chat_id", chatId, "text", text,
				"link_preview_options", Map.of("is_disabled", true));
		HttpRequest request = HttpRequest.newBuilder(URI.create(apiUrl + "/bot" + token + "/sendMessage"))
				.timeout(timeout).header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8)).build();
		HttpResponse<String> response;
		try {
			response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		} catch (HttpConnectTimeoutException | ConnectException ex) {
			return new Retry(Duration.ZERO);
		} catch (IOException ex) {
			return new Lost(ex.getClass().getSimpleName());
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return new Lost("interrupted");
		}
		return judge(response.statusCode(), response.body());
	}

	private static Result judge(int status, String body) {
		if (status == 200) {
			JsonNode answer = read(body);
			JsonNode id = answer == null ? null : answer.path("result").get("message_id");
			return answer != null && answer.path("ok").asBoolean(false) && id != null && id.canConvertToLong()
					? new Posted(id.asLong()) : new Lost("unreadable answer");
		}
		if (status == 429) {
			JsonNode answer = read(body);
			long seconds = answer == null ? 0 : answer.path("parameters").path("retry_after").asLong(0);
			return new Retry(Duration.ofSeconds(Math.max(0, seconds)));
		}
		if (status >= 400 && status < 500) {
			return new Rejected(status);
		}
		return new Lost("HTTP " + status);
	}

	private static JsonNode read(String body) {
		try {
			return JSON.readTree(body);
		} catch (JacksonException ex) {
			return null;
		}
	}
}
