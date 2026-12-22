package com.buffetttest.evaluation.report;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import com.buffetttest.evaluation.client.EvaluationClients;
import com.buffetttest.evaluation.client.PublicationRequest;
import com.buffetttest.evaluation.store.EvaluationBatchStore;

/**
 * Private report links (decision record "비공개 리포트 토큰은 만료 없음 + 관리자 폐기", system structure §4-3).
 * <ul>
 * <li>{@link #issue}: for the selection that counts at the publication cutoff and that this service verified as
 * publishable, freezes the user-facing body ({@link ReportBody}) and returns its link. Issuing again returns the same
 * link while it is live.</li>
 * <li>{@link #lookup}: the body as it was issued, for a live token; nothing for a malformed, unknown or revoked one.
 * Tokens do not expire.</li>
 * <li>{@link #revoke}: ends one link for good. A new {@link #issue} then makes a new link to the same result.</li>
 * </ul>
 */
@Service
public class ReportService {

	private final EvaluationBatchStore store;
	private final ReportStore reports;
	private final EvaluationClients clients;
	private final ReportTokens tokens;
	private final String baseUrl;
	private final Clock clock;

	@Autowired
	public ReportService(EvaluationBatchStore store, ReportStore reports, EvaluationClients clients,
			@Value("${report.token-key:}") String tokenKey, @Value("${report.base-url:}") String baseUrl) {
		this(store, reports, clients, new ReportTokens(tokenKey), baseUrl, Clock.systemUTC());
	}

	public ReportService(EvaluationBatchStore store, ReportStore reports, EvaluationClients clients, ReportTokens tokens,
			String baseUrl, Clock clock) {
		this.store = store;
		this.reports = reports;
		this.clients = clients;
		this.tokens = tokens;
		this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
		this.clock = clock;
	}

	/** Shape of the architecture example {@code report-issued.json}, plus the internal report ID. */
	public record Issued(String reportId, String selectionId, String batchId, String reportUrl, OffsetDateTime issuedAt) {}

	public Issued issue(String batchId, OffsetDateTime cutoff) {
		if (!tokens.canIssue() || baseUrl.isEmpty()) {
			throw new IllegalStateException("Report issuing needs report.token-key and report.base-url");
		}
		EvaluationBatchStore.RecordedSelection selection = store.currentSelectionRecordedBy(batchId, cutoff)
				.orElseThrow(() -> new IllegalStateException("No selection of " + batchId + " was recorded by the cutoff"));
		if (!Boolean.TRUE.equals(selection.publishable())) {
			throw new IllegalStateException("Selection " + selection.selectionId() + " was not verified as publishable");
		}
		Optional<Issued> live = live(selection.selectionId());
		if (live.isPresent()) {
			return live.get();
		}
		Map<String, Map<String, Object>> snapshots = new HashMap<>();
		Map<String, Object> body = ReportBody.build(batchId, selection.result(),
				store.selectionRequest(selection.selectionId()),
				id -> snapshots.computeIfAbsent(id, clients::getSnapshot), reports.companyNames(batchId),
				(companyId, priceDate) -> clients.relativeChart(companyId, priceDate).orElse(null));
		String reportId = "RPT-" + UUID.randomUUID();
		OffsetDateTime now = OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
		reports.insert(reportId, batchId, selection.selectionId(), ReportTokens.hash(tokens.token(reportId)), body, now);
		// Another issuer may have won the race; either way the live report is the one to link.
		return live(selection.selectionId())
				.orElseThrow(() -> new IllegalStateException("The report of " + selection.selectionId() + " was not stored"));
	}

	/**
	 * The publication request for the batch at the cutoff (architecture examples §3): candidates with the report link
	 * for a selection verified as publishable (issuing the report if needed), a link-free notice for a verified normal
	 * zero-candidate week, and nothing for every other result, which is held. Sending, duplicate prevention and the
	 * unknown state belong to the publication step.
	 */
	public Optional<Map<String, Object>> publication(String batchId, OffsetDateTime cutoff) {
		Optional<EvaluationBatchStore.RecordedSelection> found = store.currentSelectionRecordedBy(batchId, cutoff);
		if (found.isEmpty()) {
			return Optional.empty();
		}
		EvaluationBatchStore.RecordedSelection selection = found.get();
		if (Boolean.TRUE.equals(selection.publishable())) {
			Issued issued = issue(batchId, cutoff);
			Map<String, Object> report = reports.body(issued.reportId()).orElseThrow();
			return Optional.of(PublicationRequest.candidates(issued.selectionId(), issued.reportUrl(), report));
		}
		if (Boolean.TRUE.equals(selection.normalZeroCandidates())) {
			Object asOf = selection.result().get("meta") instanceof Map<?, ?> meta ? meta.get("asOf") : null;
			return Optional.of(PublicationRequest.noCandidates(selection.selectionId(), asOf));
		}
		return Optional.empty();
	}

	public Optional<Map<String, Object>> lookup(String token) {
		return ReportTokens.wellFormed(token) ? reports.liveBody(ReportTokens.hash(token)) : Optional.empty();
	}

	/** False when the report is unknown or already revoked. */
	public boolean revoke(String reportId, String reason) {
		if (reason == null || reason.isBlank()) {
			throw new IllegalArgumentException("Revoking a report needs a reason");
		}
		return reports.revoke(reportId, reason, OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC));
	}

	private Optional<Issued> live(String selectionId) {
		return reports.liveReport(selectionId).map(report -> new Issued(report.reportId(), report.selectionId(),
				report.batchId(), baseUrl + "/r/" + tokens.token(report.reportId()), report.issuedAt()));
	}
}
