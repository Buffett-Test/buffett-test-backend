package com.buffetttest.evaluation.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import com.buffetttest.evaluation.client.PublicationRequest;
import com.buffetttest.evaluation.verification.SelectionVerification;

/**
 * B03-04: the selection → report → publication examples handed to the notification service and the private web area
 * are what this code produces from the architecture's own FULL and ZERO examples (copied under
 * {@code src/test/resources/examples} from architecture main). Actual output is written to
 * {@code build/examples-actual} for review.
 */
class PublicationExamplesTest {

	private static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
	private static final Map<String, String> NAMES = Map.of("005930", "삼성전자");

	@Test
	void theFullExampleIsVerifiedPublishableAndItsReportAndPublicationMatchTheHandedExamples() throws IOException {
		Map<String, Object> request = read("large-request-full.json");
		Map<String, Object> result = result("large-job-completed-full.json");
		Map<String, Object> snapshot = read("snapshot-response.json");
		var verification = SelectionVerification.verify(request, result, id -> snapshot(id, snapshot));
		assertEquals(List.of(), verification.issues());
		assertTrue(verification.publishable());

		Map<String, Object> issued = read("report-issued.json");
		Map<String, Object> report = new LinkedHashMap<>(ReportBody.build((String) issued.get("batchId"), result, request,
				id -> snapshot(id, snapshot), NAMES, ReportTest.NO_CHART));
		report.put("issuedAt", issued.get("issuedAt"));
		Map<String, Object> publication = PublicationRequest.candidates((String) issued.get("selectionId"),
				(String) issued.get("reportUrl"), report);
		write("report-response.json", report);
		write("notification-publish-request.json", publication);

		assertEquals(read("report-response.json"), roundTrip(report));
		assertEquals(read("notification-publish-request.json"), roundTrip(publication));
		// The channel post and the report link show the same selection.
		assertEquals(List.of(issued.get("selectionId"), issued.get("selectionId")),
				List.of(report.get("selectionId"), publication.get("selectionId")));
	}

	@Test
	void theZeroExampleIsANormalZeroWithALinkFreeNotice() throws IOException {
		Map<String, Object> request = read("large-request-zero.json");
		Map<String, Object> result = result("large-job-completed-zero.json");
		Map<String, Object> snapshot = read("snapshot-response.json");
		var verification = SelectionVerification.verify(request, result, id -> snapshot(id, snapshot));
		assertEquals(List.of(), verification.issues());
		assertTrue(verification.normalZeroCandidates());
		assertFalse(verification.publishable());

		Map<String, Object> notice = PublicationRequest.noCandidates((String) result.get("selectionId"),
				((Map<?, ?>) result.get("meta")).get("asOf"));
		write("notification-publish-no-candidates.json", notice);
		assertEquals(read("notification-publish-no-candidates.json"), roundTrip(notice));
	}

	@Test
	void keyEvidenceIsTheFirstTwoOwnCitationsOfTheReasonThenThePriceBasis() {
		Map<String, Object> report = Map.of("selectionId", "SEL-1", "asOf", "2026-12-19T09:00:00+09:00",
				"candidates", List.of(Map.of("companyId", "A", "shareSummary", "요약",
						"selectionReason", "이유 [B/E09] [A/E03] [A/E01]", "priceBasis", "가격 [A/E02] [A/E03]",
						"evidence", List.of(evidence("E01"), evidence("E02"), evidence("E03")))));
		var candidate = (Map<?, ?>) ((List<?>) PublicationRequest.candidates("SEL-1", "https://x/r/t", report)
				.get("candidates")).getFirst();
		assertEquals(List.of("E03", "E01"),
				((List<?>) candidate.get("keyEvidence")).stream().map(row -> ((Map<?, ?>) row).get("id")).toList());
		assertThrows(IllegalArgumentException.class, () -> PublicationRequest.candidates("SEL-other", "https://x/r/t", report));
		assertThrows(IllegalArgumentException.class, () -> PublicationRequest.candidates("SEL-1", "https://x/r/t",
				Map.of("selectionId", "SEL-1", "candidates", List.of())));
	}

	private static Map<String, Object> evidence(String id) {
		return Map.of("id", id, "excerpt", "발췌 " + id, "periodUnit", "FY2025 / 원");
	}

	private static Map<String, Object> snapshot(String id, Map<String, Object> snapshot) {
		assertEquals(snapshot.get("snapshotId"), id);
		return snapshot;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> result(String job) throws IOException {
		return (Map<String, Object>) read(job).get("result");
	}

	private static Map<String, Object> roundTrip(Map<String, Object> value) {
		return JSON.readValue(JSON.writeValueAsString(value), new TypeReference<Map<String, Object>>() {});
	}

	private static void write(String name, Map<String, Object> value) throws IOException {
		Path dir = Path.of("build", "examples-actual");
		Files.createDirectories(dir);
		Files.writeString(dir.resolve(name), JSON.writeValueAsString(value) + "\n");
	}

	private static Map<String, Object> read(String name) throws IOException {
		try (InputStream in = PublicationExamplesTest.class.getResourceAsStream("/examples/" + name)) {
			if (in == null) {
				return Map.of("missing", name);
			}
			return JSON.readValue(in, new TypeReference<Map<String, Object>>() {});
		}
	}
}
