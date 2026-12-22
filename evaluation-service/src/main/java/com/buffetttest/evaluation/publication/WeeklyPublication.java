package com.buffetttest.evaluation.publication;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.client.NotificationClient;
import com.buffetttest.evaluation.report.ReportService;
import com.buffetttest.evaluation.store.EvaluationBatchStore;

/**
 * Monday 09:00 KST publication (system structure §4-1·§4-4, decision record §15·§30).
 * <ol>
 * <li>Decides once per batch from the selection current at 09:00 and recorded by then: candidates with the report
 * link, a link-free notice for a verified normal zero, or held with its reason. The decision is recorded before
 * anything is sent and never changes.</li>
 * <li>A held week sends no publication request; the admin is alerted.</li>
 * <li>Hands the request to the notification service until 10:00. It asks for the status first and sends the same body
 * only when the notification service has none, so a request whose answer was lost is never sent twice. Not handed
 * over by 10:00: recorded and reported to the admin.</li>
 * </ol>
 * Runs every five minutes from 09:00 to 10:55 so a restart within the hour resumes the hand-over.
 */
@Component
public class WeeklyPublication {

	private static final String KST_ZONE = "Asia/Seoul";
	private static final ZoneId KST = ZoneId.of(KST_ZONE);
	static final Duration HAND_OVER_WINDOW = Duration.ofHours(1);
	private static final Logger log = LoggerFactory.getLogger(WeeklyPublication.class);

	private final EvaluationBatchStore store;
	private final PublicationRecords records;
	private final ReportService reports;
	private final NotificationClient notification;
	private final Clock clock;

	@Autowired
	WeeklyPublication(EvaluationBatchStore store, PublicationRecords records, ReportService reports,
			NotificationClient notification) {
		this(store, records, reports, notification, Clock.systemUTC());
	}

	WeeklyPublication(EvaluationBatchStore store, PublicationRecords records, ReportService reports,
			NotificationClient notification, Clock clock) {
		this.store = store;
		this.records = records;
		this.reports = reports;
		this.notification = notification;
		this.clock = clock;
	}

	@Scheduled(cron = "0 0/5 9-10 * * MON", zone = KST_ZONE)
	void run() {
		run(clock.instant());
	}

	void run(Instant now) {
		var local = now.atZone(KST);
		if (local.getDayOfWeek() != DayOfWeek.MONDAY) {
			return;
		}
		var window = new WeeklyEvaluationWindow(local.toLocalDate().minusDays(1));
		OffsetDateTime cutoff = window.publicationCutoff();
		OffsetDateTime deadline = cutoff.plus(HAND_OVER_WINDOW);
		if (now.isBefore(cutoff.toInstant())) {
			return;
		}
		Optional<String> batchId = records.batchScheduledAt(window.evaluationAt());
		if (batchId.isEmpty()) {
			if (now.isBefore(cutoff.plusMinutes(5).toInstant())) {
				log.error("No weekly batch was scheduled for {}; nothing to publish", window.evaluationAt());
				alert("PUBLICATION_HELD", window.batchId(), null, "NO_RESULT_BY_CUTOFF",
						"이번 주 평가 배치가 없어 게시하지 않았습니다");
			}
			return;
		}
		publish(batchId.get(), cutoff, now, deadline);
	}

	/**
	 * Operator publication for the demo (decision record §43): decides from the selection recorded so far, counting now
	 * as the cutoff so any week can be published on any day, and hands it over within an hour from now. The same one
	 * decision per batch applies, so the Monday run sends nothing again.
	 */
	public Optional<PublicationRecords.Decision> publishNow(WeeklyEvaluationWindow window, Instant now) {
		Optional<String> batchId = records.batchScheduledAt(window.evaluationAt());
		if (batchId.isEmpty()) {
			return Optional.empty();
		}
		OffsetDateTime cutoff = now.atOffset(ZoneOffset.UTC);
		publish(batchId.get(), cutoff, now, cutoff.plus(HAND_OVER_WINDOW));
		return records.find(batchId.get());
	}

	private void publish(String batchId, OffsetDateTime cutoff, Instant now, OffsetDateTime deadline) {
		try {
			Optional<PublicationRecords.Decision> decision = records.find(batchId);
			if (decision.isEmpty()) {
				if (!now.isBefore(deadline.toInstant())) {
					log.error("Publication of {} was not decided by {}", batchId, deadline);
					return;
				}
				decision = Optional.of(decide(batchId, cutoff));
			}
			if (decision.get().handOverOpen()) {
				handOver(decision.get(), now, deadline);
			}
		} catch (RuntimeException ex) {
			log.error("Publication of {} stopped ({}: {})", batchId, ex.getClass().getSimpleName(), ex.getMessage());
		}
	}

	private PublicationRecords.Decision decide(String batchId, OffsetDateTime cutoff) {
		Optional<EvaluationBatchStore.SelectionAttempt> current = store.selectionHistory(batchId, cutoff).stream()
				.filter(EvaluationBatchStore.SelectionAttempt::currentAtCutoff).findFirst();
		String selectionId = current.map(EvaluationBatchStore.SelectionAttempt::selectionId).orElse(null);
		Optional<PublicationDecision.Hold> hold = PublicationDecision.hold(current);
		Map<String, Object> request = null;
		if (hold.isEmpty()) {
			try {
				request = reports.publication(batchId, cutoff).orElse(null);
			} catch (RuntimeException ex) {
				log.error("Publication request of {} could not be built ({})", batchId, ex.getMessage());
			}
			if (request == null || !selectionId.equals(request.get("selectionId"))) {
				hold = Optional.of(new PublicationDecision.Hold("NOT_PUBLISHABLE", List.of("리포트를 발급하지 못함"),
						"리포트를 발급하지 못해 게시하지 않았습니다"));
				request = null;
			}
		}
		var decision = hold.isPresent()
				? new PublicationRecords.Decision(batchId, "HELD", selectionId, hold.get().reason(), hold.get().issues(), null,
						now(), null, null)
				: new PublicationRecords.Decision(batchId, (String) request.get("kind"), selectionId, null, null, request,
						now(), null, null);
		if (records.insert(decision)) {
			log.info("Publication of {} decided: {} {}", batchId, decision.decision(),
					hold.map(PublicationDecision.Hold::reason).orElse(selectionId));
			Optional<String> evaluated = partialCounts(batchId, cutoff);
			if (hold.isPresent()) {
				alert("PUBLICATION_HELD", batchId, selectionId, hold.get().reason(),
						hold.get().detail() + evaluated.map(counts -> ". " + counts).orElse(""));
			} else if (evaluated.isPresent()) {
				alert("PUBLISHED_PARTIAL", batchId, selectionId, null,
						"일부 기업의 평가가 빠진 채 후보를 게시합니다. " + evaluated.get());
			}
		}
		return records.find(batchId).orElseThrow();
	}

	/** How many companies of a PARTIAL result were evaluated. For the admin only: readers are not told. */
	private Optional<String> partialCounts(String batchId, OffsetDateTime cutoff) {
		Map<String, Object> result = store.currentSelectionRecordedBy(batchId, cutoff)
				.map(EvaluationBatchStore.RecordedSelection::result).orElse(Map.of());
		if (!"PARTIAL".equals(result.get("completion")) || !(result.get("counts") instanceof Map<?, ?> counts)
				|| !(counts.get("total") instanceof Integer total) || !(counts.get("failed") instanceof Integer failed)
				|| !(counts.get("notEvaluated") instanceof Integer notEvaluated)
				|| !(counts.get("reviewRequired") instanceof Integer reviewRequired)) {
			return Optional.empty();
		}
		return Optional.of("평가 대상 " + total + "곳 중 " + (total - failed - notEvaluated - reviewRequired) + "곳 평가(실패 "
				+ failed + "·미평가 " + notEvaluated + "·재검토 " + reviewRequired + ")");
	}

	private void handOver(PublicationRecords.Decision decision, Instant now, OffsetDateTime deadline) {
		String batchId = decision.batchId();
		String selectionId = decision.selectionId();
		if (!now.isBefore(deadline.toInstant())) {
			records.deliveryFailed(batchId, now());
			log.error("Publication {} of {} was not handed over by {}", selectionId, batchId, deadline);
			alert("DELIVERY_FAILED", batchId, selectionId, null, "월요일 10:00까지 알림 서비스에 게시 요청을 넘기지 못했습니다");
			return;
		}
		NotificationClient.Answer answer = notification.status(selectionId);
		if (answer == NotificationClient.Answer.NOT_FOUND) {
			answer = notification.publish(decision.request());
			if (answer == NotificationClient.Answer.NO_ANSWER) {
				answer = notification.status(selectionId);
			}
		}
		switch (answer) {
			case HANDED_OVER -> {
				records.delivered(batchId, now());
				log.info("Publication {} of {} handed to the notification service", selectionId, batchId);
			}
			case REJECTED -> {
				records.deliveryFailed(batchId, now());
				alert("DELIVERY_FAILED", batchId, selectionId, null, "알림 서비스가 게시 요청을 거절했습니다");
			}
			case NOT_FOUND, NO_ANSWER -> log.warn("Publication {} of {} not handed over yet; retrying until {}",
					selectionId, batchId, deadline);
		}
	}

	private void alert(String kind, String batchId, String selectionId, String reason, String detail) {
		Map<String, Object> alert = new LinkedHashMap<>();
		alert.put("kind", kind);
		alert.put("batchId", batchId);
		alert.put("selectionId", selectionId);
		alert.put("reason", reason);
		alert.put("detail", detail);
		alert.put("occurredAt", now().atZoneSameInstant(KST).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
		notification.alert(alert);
	}

	private OffsetDateTime now() {
		return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
	}
}
