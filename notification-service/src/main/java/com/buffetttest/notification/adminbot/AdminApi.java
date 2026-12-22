package com.buffetttest.notification.adminbot;

import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * The admin APIs the admin chat calls (backend #50), over HTTP: week status, recovery and report revocation on the
 * evaluation service, and resend on this service through its own HTTP route, so every command crosses one boundary.
 * Each call is made once; nothing here retries.
 */
@Component
class AdminApi {

	private static final Logger log = LoggerFactory.getLogger(AdminApi.class);

	/** The answer to one call. */
	sealed interface Answer permits Ok, Failed, NotSent, NoAnswer {}

	/** 2xx with its JSON body. */
	record Ok(Map<String, Object> body) implements Answer {}

	/** 4xx or 5xx with the {@code {"error": code}} body (code null when unreadable). */
	record Failed(int status, String error) implements Answer {}

	/** The connection failed before the request was sent: nothing happened. */
	record NotSent() implements Answer {}

	/** Sent, but the answer never came (timeout, cut connection): it may have run. */
	record NoAnswer() implements Answer {}

	private final RestClient evaluation;
	private final RestClient evaluate;
	private final RestClient notification;

	@Autowired
	AdminApi(@Value("${evaluation.url}") String evaluationUrl,
			@Value("${telegram.admin-bot.notification-url}") String notificationUrl) {
		// A resend waits for the channel post and then the PUBLISHED alert, each up to 5 s to connect and 15 s to
		// answer (40 s), so the read timeout is well above that: a resend that posted is not reported as unknown.
		// An evaluate answers only after screening, which took about 80 s on 2026-12-21; 3 min stays under the
		// 5 min after which commands sent meanwhile are dropped as stale (telegram.admin-bot.stale-after).
		this(evaluationUrl, notificationUrl, Duration.ofSeconds(60), Duration.ofMinutes(3));
	}

	AdminApi(String evaluationUrl, String notificationUrl, Duration readTimeout) {
		this(evaluationUrl, notificationUrl, readTimeout, readTimeout);
	}

	AdminApi(String evaluationUrl, String notificationUrl, Duration readTimeout, Duration evaluateTimeout) {
		this.evaluation = client(evaluationUrl, readTimeout);
		this.evaluate = client(evaluationUrl, evaluateTimeout);
		this.notification = client(notificationUrl, readTimeout);
	}

	private static RestClient client(String baseUrl, Duration readTimeout) {
		HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
				.connectTimeout(Duration.ofSeconds(3)).build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(readTimeout);
		return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
	}

	/** {@code GET /admin/weekly/status?sunday=}. */
	Answer status(LocalDate sunday) {
		return call(() -> evaluation.get().uri("/admin/weekly/status?sunday={sunday}", sunday).retrieve()
				.body(Map.class));
	}

	/** {@code POST /admin/weekly/recover?sunday=}: 202 at once, the run goes on in the background. */
	Answer recover(LocalDate sunday) {
		return call(() -> evaluation.post().uri("/admin/weekly/recover?sunday={sunday}", sunday).retrieve()
				.body(Map.class));
	}

	/** {@code POST /admin/weekly/evaluate?sunday=}: screens and claims the week, then 202; the run goes on in the background. */
	Answer evaluate(LocalDate sunday) {
		return call(() -> evaluate.post().uri("/admin/weekly/evaluate?sunday={sunday}", sunday).retrieve()
				.body(Map.class));
	}

	/** {@code POST /admin/weekly/publish?sunday=}: decides the week now and hands the post over (backend #57). */
	Answer publish(LocalDate sunday) {
		return call(() -> evaluation.post().uri("/admin/weekly/publish?sunday={sunday}", sunday).retrieve()
				.body(Map.class));
	}

	/** {@code POST /admin/reports/{reportId}/revoke} with the reason. */
	Answer revoke(String reportId, String reason) {
		return call(() -> evaluation.post().uri("/admin/reports/{reportId}/revoke", reportId)
				.body(Map.of("reason", reason)).retrieve().body(Map.class));
	}

	/** {@code GET /v1/publications/{selectionId}}: the post as it stands, for the resend summary. */
	Answer publication(String selectionId) {
		return call(() -> notification.get().uri("/v1/publications/{selectionId}", selectionId).retrieve()
				.body(Map.class));
	}

	/** {@code POST /admin/publications/{selectionId}/resend}: one Telegram call, answered when it is judged. */
	Answer resend(String selectionId, boolean confirmedNotPosted) {
		return call(() -> notification.post().uri("/admin/publications/{selectionId}/resend", selectionId)
				.body(confirmedNotPosted ? Map.of("confirmedNotPosted", true) : Map.of()).retrieve().body(Map.class));
	}

	@SuppressWarnings("unchecked")
	private static Answer call(Supplier<Map> request) {
		try {
			Map<String, Object> body = request.get();
			return new Ok(body == null ? Map.of() : body);
		} catch (RestClientResponseException ex) {
			String error = null;
			try {
				Map<?, ?> body = ex.getResponseBodyAs(Map.class);
				error = body != null && body.get("error") instanceof String code ? code : null;
			} catch (RuntimeException unreadable) {
				// No readable error body: the status alone is reported.
			}
			return new Failed(ex.getStatusCode().value(), error);
		} catch (ResourceAccessException ex) {
			if (notSent(ex)) {
				log.warn("Admin API call not sent: {}", ex.getMessage());
				return new NotSent();
			}
			log.warn("Admin API gave no answer: {}", ex.getMessage());
			return new NoAnswer();
		} catch (RestClientException ex) {
			log.warn("Admin API gave no answer: {}", ex.getMessage());
			return new NoAnswer();
		}
	}

	private static boolean notSent(ResourceAccessException ex) {
		for (Throwable cause = ex.getCause(); cause != null; cause = cause.getCause()) {
			if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException) {
				return true;
			}
			if (cause instanceof IOException && !(cause instanceof java.net.http.HttpTimeoutException)
					&& cause.getMessage() != null && cause.getMessage().contains("Connection refused")) {
				return true;
			}
		}
		return false;
	}
}
