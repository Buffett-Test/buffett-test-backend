package com.buffetttest.evaluation.client;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * The notification service's internal API (decision record §30): publication requests, their status and admin
 * alerts. Answers are reduced to what the hand-over needs; an answer that never came is {@link Answer#NO_ANSWER}.
 */
@Component
public class NotificationClient {

	private static final Logger log = LoggerFactory.getLogger(NotificationClient.class);

	public enum Answer {
		/** The notification service has the publication (202 to the request, 200 to the status). */
		HANDED_OVER,
		/** 4xx to the request: sending the same body again cannot succeed. */
		REJECTED,
		/** {@code 404 PUBLICATION_NOT_FOUND}: the notification service has no publication with this selectionId. */
		NOT_FOUND,
		/** No answer, a cut connection or a 5xx: whether it arrived is unknown. */
		NO_ANSWER
	}

	private final RestClient notification;

	public NotificationClient(@Value("${notification.url}") String baseUrl) {
		HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
				.connectTimeout(Duration.ofSeconds(3)).build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(Duration.ofSeconds(30));
		this.notification = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
	}

	public Answer publish(Map<String, Object> request) {
		try {
			notification.post().uri("/v1/publications").body(request).retrieve().toBodilessEntity();
			return Answer.HANDED_OVER;
		} catch (RestClientResponseException ex) {
			if (ex.getStatusCode().is4xxClientError()) {
				log.error("Notification service rejected publication {}: HTTP {} {}", request.get("selectionId"),
						ex.getStatusCode().value(), ex.getResponseBodyAsString());
				return Answer.REJECTED;
			}
			return Answer.NO_ANSWER;
		} catch (RestClientException ex) {
			return Answer.NO_ANSWER;
		}
	}

	public Answer status(String selectionId) {
		try {
			notification.get().uri("/v1/publications/{selectionId}", selectionId).retrieve().toBodilessEntity();
			return Answer.HANDED_OVER;
		} catch (RestClientResponseException ex) {
			Map<?, ?> body = ex.getStatusCode().value() == 404 ? readError(ex) : null;
			return body != null && "PUBLICATION_NOT_FOUND".equals(body.get("error")) ? Answer.NOT_FOUND : Answer.NO_ANSWER;
		} catch (RestClientException ex) {
			return Answer.NO_ANSWER;
		}
	}

	/**
	 * The channel post as the notification service reports it, for the admin status (backend #50). Empty when it has no
	 * publication with this selectionId; an exception when it cannot be read.
	 */
	@SuppressWarnings("unchecked")
	public java.util.Optional<Map<String, Object>> publicationStatus(String selectionId) {
		try {
			return java.util.Optional.ofNullable(notification.get().uri("/v1/publications/{selectionId}", selectionId)
					.retrieve().body(Map.class));
		} catch (RestClientResponseException ex) {
			Map<?, ?> body = ex.getStatusCode().value() == 404 ? readError(ex) : null;
			if (body != null && "PUBLICATION_NOT_FOUND".equals(body.get("error"))) {
				return java.util.Optional.empty();
			}
			throw ex;
		}
	}

	/** Sent once; the result is only logged (decision record §30). */
	public void alert(Map<String, Object> alert) {
		try {
			notification.post().uri("/v1/admin-alerts").body(alert).retrieve().toBodilessEntity();
			log.info("Admin alert {} for {} handed to the notification service", alert.get("kind"), alert.get("batchId"));
		} catch (RestClientException ex) {
			log.error("Admin alert {} for {} was not handed over ({})", alert.get("kind"), alert.get("batchId"),
					ex.getClass().getSimpleName());
		}
	}

	private static Map<?, ?> readError(RestClientResponseException ex) {
		try {
			return ex.getResponseBodyAs(Map.class);
		} catch (RuntimeException unreadable) {
			return null;
		}
	}
}
