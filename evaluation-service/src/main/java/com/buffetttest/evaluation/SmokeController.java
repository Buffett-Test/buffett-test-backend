package com.buffetttest.evaluation;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

// M1 흐름 확인용: 스냅샷 조회(데이터 서비스) → Small 평가(AI 워커) → 결과 반환.
// ponytail: 저장·재시도·스케줄러 없는 임시 경로. 평가 서비스 본체(B02)가 만들어지면 지운다.
@RestController
class SmokeController {

	private final EvaluationClients clients;

	SmokeController(EvaluationClients clients) {
		this.clients = clients;
	}

	@PostMapping("/v1/smoke/small/{snapshotId}")
	Map<String, Object> small(@PathVariable String snapshotId) throws InterruptedException {
		Map<String, Object> snapshot = clients.getSnapshot(snapshotId);
		String companyId = (String) snapshot.get("companyId");
		EvaluationBatch batch = new EvaluationBatch("SMOKE", OffsetDateTime.parse((String) snapshot.get("asOf")), List.of());
		String jobId = clients.submitSmall(batch, companyId, "EV-smoke-" + snapshotId, snapshotId, snapshot);

		for (int i = 0; i < 20; i++) {
			Map<String, Object> job = clients.getJob(jobId);
			if ("COMPLETED".equals(job.get("status")) || "FAILED".equals(job.get("status"))) {
				return job;
			}
			Thread.sleep(500);
		}
		throw new IllegalStateException("job not finished: " + jobId);
	}
}
