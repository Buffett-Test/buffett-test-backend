package com.buffetttest.evaluation;

import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

// M1 흐름 확인용: 스냅샷 조회(데이터 서비스) → Small 평가(AI 워커) → 결과 반환.
// ponytail: 저장·재시도·스케줄러 없는 임시 경로. 평가 서비스 본체(B02)가 만들어지면 지운다.
@RestController
class SmokeController {

	private final RestClient data;
	private final RestClient processor;

	SmokeController(@Value("${data.url}") String dataUrl, @Value("${processor.url}") String processorUrl) {
		this.data = client(dataUrl);
		this.processor = client(processorUrl);
	}

	// HTTP/1.1 고정: JDK 클라이언트의 h2c 업그레이드 시도가 uvicorn에서 POST 본문을 잃는다
	private static RestClient client(String baseUrl) {
		HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
		return RestClient.builder().baseUrl(baseUrl).requestFactory(new JdkClientHttpRequestFactory(http)).build();
	}

	@PostMapping("/v1/smoke/small/{snapshotId}")
	Map<String, Object> small(@PathVariable String snapshotId) throws InterruptedException {
		Map<String, Object> snapshot = data.get().uri("/v1/snapshots/{id}", snapshotId).retrieve().body(MAP);

		String companyId = (String) snapshot.get("companyId");
		Map<String, Object> request = Map.of(
				"meta", Map.of("contractVersion", 2, "batchId", "SMOKE", "asOf", snapshot.get("asOf"),
						"variant", "D0", "timeMode", "STRICT"),
				"companyId", companyId,
				"evaluationId", "EV-smoke-" + snapshotId,
				"snapshotId", snapshotId,
				"snapshot", snapshot,
				"conditions", List.of());

		String jobId = (String) processor.post().uri("/v1/small-evaluations").body(request)
				.retrieve().body(MAP).get("jobId");

		for (int i = 0; i < 20; i++) {
			Map<String, Object> job = processor.get().uri("/v1/jobs/{id}", jobId).retrieve().body(MAP);
			if ("COMPLETED".equals(job.get("status")) || "FAILED".equals(job.get("status"))) {
				return job;
			}
			Thread.sleep(500);
		}
		throw new IllegalStateException("job not finished: " + jobId);
	}

	private static final org.springframework.core.ParameterizedTypeReference<Map<String, Object>> MAP =
			new org.springframework.core.ParameterizedTypeReference<>() {};
}
