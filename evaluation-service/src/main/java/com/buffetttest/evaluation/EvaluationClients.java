package com.buffetttest.evaluation;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
class EvaluationClients {

	private static final Logger log = LoggerFactory.getLogger(EvaluationClients.class);
	private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT = new ParameterizedTypeReference<>() {};

	private final RestClient data;
	private final RestClient processor;

	EvaluationClients(@Value("${data.url}") String dataUrl, @Value("${processor.url}") String processorUrl) {
		this.data = client(dataUrl, Duration.ofMinutes(2));
		this.processor = client(processorUrl, Duration.ofSeconds(10));
	}

	private static RestClient client(String baseUrl, Duration readTimeout) {
		// Uvicorn can lose the POST body during a cleartext HTTP/2 upgrade.
		HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
				.connectTimeout(Duration.ofSeconds(3)).build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(readTimeout);
		return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
	}

	Map<String, Object> prepareSnapshots(WeeklyEvaluationWindow window, LocalDate actualPriceDate, List<String> companyIds) {
		Map<String, Object> result = data.post().uri("/v1/snapshots")
				.body(Map.of("companyIds", List.copyOf(companyIds), "asOf", window.asOf().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
						"priceDate", actualPriceDate.toString()))
				.retrieve().body(JSON_OBJECT);
		if (result == null || !EvaluationBatch.sameInstant(result.get("asOf"), window.asOf())
				|| !(result.get("snapshots") instanceof List<?>) || !(result.get("failed") instanceof List<?>)) {
			throw new IllegalStateException("Data service returned an invalid snapshot batch");
		}
		return result;
	}

	/**
	 * Batch screening metrics for the weekly cutoff. The data service moves a Friday holiday to the
	 * previous trading day and answers 409 when the requested day is not published yet.
	 */
	Map<String, Object> screeningMetrics(WeeklyEvaluationWindow window) {
		try {
			return data.get().uri("/v1/screening-metrics?priceDate={priceDate}&asOf={asOf}",
					window.requestedPriceDate().format(DateTimeFormatter.BASIC_ISO_DATE),
					window.asOf().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
					.retrieve().body(JSON_OBJECT);
		} catch (RestClientResponseException ex) {
			Map<?, ?> error = ex.getResponseBodyAs(Map.class);
			Object message = error == null ? null : error.get("message");
			throw new IllegalStateException("Data service rejected screening metrics: HTTP "
					+ ex.getStatusCode().value() + (message == null ? "" : " " + message), ex);
		}
	}

	Map<String, Object> getSnapshot(String snapshotId) {
		Map<String, Object> snapshot = data.get().uri("/v1/snapshots/{id}", snapshotId).retrieve().body(JSON_OBJECT);
		if (snapshot == null || !snapshotId.equals(snapshot.get("snapshotId"))) {
			throw new IllegalStateException("Data service did not return the requested snapshot");
		}
		return snapshot;
	}

	/**
	 * The market-relative chart of one company at the snapshot price date (YYYYMMDD), from the data service's internal
	 * API (A05 §4-1, decision record §32). The chart only adds to a report, so a company without one (404 not a current
	 * constituent, 422 no price that day) or a data service that fails gives nothing instead of stopping the report.
	 */
	Optional<Map<String, Object>> relativeChart(String stockCode, String priceDate) {
		try {
			return Optional.ofNullable(data.get().uri("/v1/relative-chart?stockCode={stockCode}&priceDate={priceDate}",
					stockCode, priceDate).retrieve().body(JSON_OBJECT));
		} catch (RestClientException ex) {
			log.warn("No relative chart for {} at {}: {}", stockCode, priceDate, ex.getMessage());
			return Optional.empty();
		}
	}

	String submitSmall(EvaluationBatch batch, String companyId, String evaluationId, String snapshotId,
			Map<String, Object> snapshot) {
		return submit("/v1/small-evaluations", batch.smallRequest(companyId, evaluationId, snapshotId, snapshot));
	}

	String submitSelection(EvaluationBatch batch, String selectionId, List<EvaluationBatch.SelectionEntry> entries) {
		return submitSelection(batch.selectionRequest(selectionId, entries));
	}

	String submitSelection(Map<String, Object> request) {
		return submit("/v1/batch-selections", request);
	}

	private String submit(String path, Map<String, Object> request) {
		ResponseEntity<Map<String, Object>> response = processor.post().uri(path).body(request)
				.retrieve().toEntity(JSON_OBJECT);
		Map<String, Object> body = response.getBody();
		if (response.getStatusCode().value() != HttpStatus.ACCEPTED.value() || body == null
				|| !(body.get("jobId") instanceof String jobId) || jobId.isBlank()) {
			throw new IllegalStateException("Processor submission did not return 202 and a jobId");
		}
		return jobId;
	}

	Map<String, Object> getJob(String jobId) {
		Map<String, Object> job = processor.get().uri("/v1/jobs/{id}", jobId).retrieve().body(JSON_OBJECT);
		if (job == null || !jobId.equals(job.get("jobId"))
				|| !(job.get("status") instanceof String status)) {
			throw new IllegalStateException("Processor did not return the requested job and its status");
		}
		switch (status) {
			case "QUEUED", "RUNNING" -> { }
			case "COMPLETED" -> requireObject(job.get("result"), "result");
			case "FAILED" -> requireObject(job.get("error"), "error");
			default -> throw new IllegalStateException("Processor returned an unknown job status");
		}
		return job;
	}

	private static void requireObject(Object value, String field) {
		if (!(value instanceof Map<?, ?>)) {
			throw new IllegalStateException("Processor job is missing its " + field);
		}
	}
}
