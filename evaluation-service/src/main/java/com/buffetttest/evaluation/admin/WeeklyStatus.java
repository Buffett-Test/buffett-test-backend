package com.buffetttest.evaluation.admin;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.client.NotificationClient;
import com.buffetttest.evaluation.publication.PublicationRecords;
import com.buffetttest.evaluation.report.ReportStore;
import com.buffetttest.evaluation.run.BatchRuns;
import com.buffetttest.evaluation.store.EvaluationBatchStore;
import com.buffetttest.evaluation.store.EvaluationBatchStore.SmallAttempt;


/**
 * {@code GET /admin/weekly/status} (backend #50): one week for the admin chat. Small per company (the current attempt
 * and how many there were), every selection attempt, the publication decision, the channel post as the notification
 * service reports it, and the reports of the batch. No report link or token.
 */
@Service
class WeeklyStatus {

	private final EvaluationBatchStore store;
	private final PublicationRecords records;
	private final ReportStore reports;
	private final NotificationClient notification;
	private final BatchRuns runs;

	WeeklyStatus(EvaluationBatchStore store, PublicationRecords records, ReportStore reports,
			NotificationClient notification, BatchRuns runs) {
		this.store = store;
		this.records = records;
		this.reports = reports;
		this.notification = notification;
		this.runs = runs;
	}

	/** Empty when the week has no batch. */
	Optional<Map<String, Object>> of(WeeklyEvaluationWindow window) {
		Optional<String> found = records.batchScheduledAt(window.evaluationAt());
		if (found.isEmpty()) {
			return Optional.empty();
		}
		String batchId = found.get();
		var batch = store.weeklyBatch(batchId).orElseThrow();
		var decision = records.find(batchId);
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("batchId", batchId);
		body.put("asOf", ReportStore.kst(batch.batch().asOf()));
		body.put("priceDate", batch.priceDate().toString());
		body.put("claimedAt", kst(batch.claimedAt()));
		body.put("publicationCutoff", ReportStore.kst(window.publicationCutoff()));
		body.put("running", runs.running(batchId).isPresent());
		body.put("small", small(batchId));
		// Manual publication counts its own time as the cutoff (decision record §45).
		OffsetDateTime cutoff = decision.map(PublicationRecords.Decision::decidedAt).orElse(window.publicationCutoff());
		body.put("selections", store.selectionHistory(batchId, cutoff).stream().map(attempt -> {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("selectionId", attempt.selectionId());
			row.put("beganAt", kst(attempt.beganAt()));
			row.put("status", attempt.status());
			row.put("completion", attempt.completion());
			row.put("batchResult", attempt.batchResult());
			row.put("publishable", attempt.publishable());
			row.put("current", attempt.current());
			row.put("recordedByCutoff", attempt.recordedByCutoff());
			return row;
		}).toList());
		body.put("publication", decision.map(WeeklyStatus::publication).orElse(null));
		body.put("notification", null);
		decision.filter(d -> d.selectionId() != null && !"HELD".equals(d.decision())).ifPresent(d -> {
			try {
				body.put("notification", notification.publicationStatus(d.selectionId()).map(WeeklyStatus::post).orElse(null));
			} catch (RuntimeException ex) {
				body.put("notificationError", "UNAVAILABLE");
			}
		});
		body.put("reports", reports.reports(batchId).stream().map(report -> {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("reportId", report.reportId());
			row.put("selectionId", report.selectionId());
			row.put("issuedAt", kst(report.issuedAt()));
			row.put("revokedAt", kst(report.revokedAt()));
			return row;
		}).toList());
		return Optional.of(body);
	}

	private Map<String, Object> small(String batchId) {
		List<SmallAttempt> history = store.smallHistory(batchId);
		Map<String, String> names = reports.companyNames(batchId);
		Map<String, Integer> counts = new LinkedHashMap<>();
		List<Map<String, Object>> companies = new ArrayList<>();
		for (String companyId : store.planCompanies(batchId)) {
			List<SmallAttempt> attempts = history.stream().filter(a -> a.companyId().equals(companyId)).toList();
			SmallAttempt current = attempts.stream().filter(SmallAttempt::current).findFirst().orElse(null);
			String status = current == null || (current.status() == null && current.jobId() == null) ? "NOT_SUBMITTED"
					: current.status() == null ? "PENDING" : current.status();
			counts.merge(status, 1, Integer::sum);
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("companyId", companyId);
			row.put("name", names.get(companyId));
			row.put("status", status);
			row.put("attempts", attempts.size());
			row.put("reviewReason", current == null ? null : current.reviewReason());
			row.put("errorCode", "FAILED".equals(status) ? errorCode(current.evaluationId()) : null);
			companies.add(row);
		}
		Map<String, Object> small = new LinkedHashMap<>();
		small.put("total", companies.size());
		small.put("completed", counts.getOrDefault("COMPLETED", 0));
		small.put("failed", counts.getOrDefault("FAILED", 0));
		small.put("pending", counts.getOrDefault("PENDING", 0));
		small.put("notSubmitted", counts.getOrDefault("NOT_SUBMITTED", 0));
		small.put("companies", companies);
		return small;
	}

	private String errorCode(String evaluationId) {
		return store.smallResult(evaluationId).map(EvaluationBatchStore.TerminalResult::error)
				.map(error -> error.get("code")).map(String::valueOf).orElse(null);
	}

	/** The decision without its request: the request holds the report link. */
	private static Map<String, Object> publication(PublicationRecords.Decision decision) {
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("decision", decision.decision());
		row.put("selectionId", decision.selectionId());
		row.put("holdReason", decision.holdReason());
		row.put("holdIssues", decision.holdIssues());
		row.put("decidedAt", kst(decision.decidedAt()));
		row.put("delivered", decision.deliveredAt() != null);
		row.put("deliveryFailed", decision.deliveryFailedAt() != null);
		return row;
	}

	/** Named fields only, so nothing else the notification service may add reaches the chat. */
	private static Map<String, Object> post(Map<String, Object> status) {
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("status", status.get("status"));
		row.put("postedAt", status.get("postedAt"));
		row.put("attempts", status.get("attempts"));
		row.put("errorCode", status.get("error") instanceof Map<?, ?> error ? error.get("code") : null);
		row.put("resends", status.getOrDefault("resends", 0));
		return row;
	}

	private static String kst(OffsetDateTime at) {
		return at == null ? null : ReportStore.kst(at);
	}
}
