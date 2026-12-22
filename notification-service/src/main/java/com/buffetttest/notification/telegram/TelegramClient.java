package com.buffetttest.notification.telegram;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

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
public class TelegramClient {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** The result of one call. */
	public sealed interface Result permits Posted, Rejected, Retry, Lost {}

	/** {@code 200 ok:true}. */
	public record Posted(long messageId) implements Result {}

	/** {@code 4xx} other than 429: certainly not posted, not worth retrying. */
	public record Rejected(int httpStatus) implements Result {}

	/** {@code 429} or a connection that failed before the request was sent: certainly not posted. */
	public record Retry(Duration after) implements Result {}

	/** {@code 5xx}, an unreadable answer, or a timeout or cut after the request was sent: may have been posted. */
	public record Lost(String reason) implements Result {}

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

	public boolean configured() {
		return !token.isEmpty();
	}

	public Result send(String chatId, String text) {
		return sendMessage(Map.of("chat_id", chatId, "text", text, "link_preview_options", Map.of("is_disabled", true)));
	}

	/** As {@link #send}, but the message arrives without a notification sound. */
	public Result sendSilently(String chatId, String text) {
		return sendMessage(Map.of("chat_id", chatId, "text", text, "link_preview_options", Map.of("is_disabled", true),
				"disable_notification", true));
	}

	private Result sendMessage(Map<String, Object> body) {
		if (!configured()) {
			throw new IllegalStateException("Telegram bot token is not configured");
		}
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

	/** The result of one {@code getUpdates} long poll. Reading has no side effect, so every failure may be retried. */
	sealed interface Polled permits Updates, Conflict, Refused, RetryPoll {}

	/** {@code 200 ok:true}: the updates, oldest first (possibly none). */
	public record Updates(List<JsonNode> updates) implements Polled {}

	/** {@code 409}: another getUpdates (or a webhook) is active for this bot. */
	public record Conflict() implements Polled {}

	/** Other {@code 4xx}: the token or the request is wrong; polling again will not help soon. */
	public record Refused(int httpStatus) implements Polled {}

	/** {@code 429}, {@code 5xx}, an unreadable answer, a timeout or a cut connection. */
	public record RetryPoll(Duration after, String reason) implements Polled {}

	/**
	 * Long-polls the admin bot's updates after {@code offset} (all pending ones when empty), waiting up to
	 * {@code wait} on Telegram's side. Only {@code message} updates are asked for. Confirms every update before
	 * {@code offset} to Telegram.
	 */
	public Polled getUpdates(OptionalLong offset, Duration wait) {
		if (!configured()) {
			throw new IllegalStateException("Telegram bot token is not configured");
		}
		Map<String, Object> body = new LinkedHashMap<>();
		offset.ifPresent(value -> body.put("offset", value));
		body.put("timeout", wait.toSeconds());
		body.put("allowed_updates", List.of("message"));
		HttpRequest request = HttpRequest.newBuilder(URI.create(apiUrl + "/bot" + token + "/getUpdates"))
				.timeout(wait.plus(timeout)).header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8)).build();
		HttpResponse<String> response;
		try {
			response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		} catch (IOException ex) {
			return new RetryPoll(Duration.ZERO, ex.getClass().getSimpleName());
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return new RetryPoll(Duration.ZERO, "interrupted");
		}
		int status = response.statusCode();
		JsonNode answer = read(response.body());
		if (status == 200) {
			JsonNode result = answer == null || !answer.path("ok").asBoolean(false) ? null : answer.get("result");
			if (result == null || !result.isArray()) {
				return new RetryPoll(Duration.ZERO, "unreadable answer");
			}
			List<JsonNode> updates = new ArrayList<>();
			result.forEach(updates::add);
			return new Updates(List.copyOf(updates));
		}
		if (status == 409) {
			return new Conflict();
		}
		if (status == 429) {
			long seconds = answer == null ? 0 : answer.path("parameters").path("retry_after").asLong(0);
			return new RetryPoll(Duration.ofSeconds(Math.max(0, seconds)), "HTTP 429");
		}
		if (status >= 400 && status < 500) {
			return new Refused(status);
		}
		return new RetryPoll(Duration.ZERO, "HTTP " + status);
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
