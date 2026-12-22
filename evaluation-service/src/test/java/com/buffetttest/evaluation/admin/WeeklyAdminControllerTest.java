package com.buffetttest.evaluation.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationPlan;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.publication.PublicationRecords;
import com.buffetttest.evaluation.publication.WeeklyPublication;
import com.buffetttest.evaluation.run.BatchRuns;
import com.buffetttest.evaluation.run.WeeklyEvaluationScheduler;

/** Manual weekly run for the demo and submission period (decision record §43). The schedule stays as it is. */
class WeeklyAdminControllerTest {

	private static final WeeklyEvaluationWindow WINDOW = new WeeklyEvaluationWindow(LocalDate.parse("2026-12-20"));
	private static final WeeklyEvaluationPlan PLAN = new WeeklyEvaluationPlan(
			new EvaluationBatch("2026-W51", WINDOW.asOf(), List.of()), WINDOW, WINDOW.requestedPriceDate(), List.of("A", "B"));
	/** Saturday 2026-12-19 21:00 KST. */
	private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");

	private final WeeklyEvaluationScheduler scheduler = mock(WeeklyEvaluationScheduler.class);
	private final WeeklyPublication publication = mock(WeeklyPublication.class);
	private final List<Runnable> background = new ArrayList<>();
	private final BatchRuns runs = new BatchRuns();
	private final WeeklyAdminController controller = new WeeklyAdminController(scheduler, publication, runs,
			Clock.fixed(NOW, ZoneOffset.UTC), background::add);

	@Test
	void evaluateDefaultsToTheComingSundayAndRunsTheWeekInTheBackground() {
		when(scheduler.claimNow(WINDOW, NOW)).thenReturn(Optional.of(PLAN));

		var response = controller.evaluate(null);

		assertEquals(202, response.getStatusCode().value());
		assertEquals(Map.of("batchId", "2026-W51", "asOf", "2026-12-19T09:00+09:00", "priceDate", "2026-12-18",
				"companies", 2), response.getBody());
		verify(scheduler, never()).dispatch(any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
		assertEquals(1, background.size());
		background.getFirst().run();
		// Manual runs collect until a day after the start, like Sunday 09:00 to Monday 09:00 (decision record §45),
		// and are marked manual so the finished alert says to publish with /publish (backend #57).
		verify(scheduler).dispatch(PLAN, NOW.plus(java.time.Duration.ofDays(1)), true);
	}

	@Test
	void aWeekAlreadyRunOrWithoutTargetsIsNotStartedAgainAndSaysWhich() {
		when(scheduler.claimNow(eq(WINDOW), any())).thenReturn(Optional.empty());
		when(scheduler.planned(WINDOW)).thenReturn(true);

		var claimed = controller.evaluate(LocalDate.parse("2026-12-20"));
		assertEquals(409, claimed.getStatusCode().value());
		assertEquals(Map.of("error", "ALREADY_CLAIMED"), claimed.getBody());

		when(scheduler.planned(WINDOW)).thenReturn(false);
		var none = controller.evaluate(LocalDate.parse("2026-12-20"));
		assertEquals(409, none.getStatusCode().value());
		assertEquals(Map.of("error", "NO_TARGETS"), none.getBody());
		assertEquals(List.of(), background);
	}

	@Test
	void aDateThatIsNotASundayIsRefusedWithACode() {
		var evaluate = controller.evaluate(LocalDate.parse("2026-12-21"));
		var publish = controller.publish(LocalDate.parse("2026-12-21"));

		assertEquals(400, evaluate.getStatusCode().value());
		assertEquals(Map.of("error", "INVALID_SUNDAY"), evaluate.getBody());
		assertEquals(400, publish.getStatusCode().value());
		assertEquals(Map.of("error", "INVALID_SUNDAY"), publish.getBody());
		verify(scheduler, never()).claimNow(any(), any());
		verify(publication, never()).publishNow(any(), any());
	}

	@Test
	void publishIsRefusedWhileTheWeekIsEvaluatedOrRecoveredSoItIsNotHeldTooEarly() {
		for (BatchRuns.Kind kind : BatchRuns.Kind.values()) {
			runs.start("2026-W51", kind);
			var response = controller.publish(LocalDate.parse("2026-12-20"));
			runs.finish("2026-W51");

			assertEquals(409, response.getStatusCode().value(), kind.name());
			assertEquals(Map.of("error", "EVALUATION_RUNNING"), response.getBody());
		}
		verify(publication, never()).publishNow(any(), any());
	}

	@Test
	void publishReturnsTheRecordedDecision() {
		var decision = new PublicationRecords.Decision("2026-W51", "CANDIDATES", "SEL-1", null, null, Map.of(),
				NOW.atOffset(ZoneOffset.UTC), NOW.atOffset(ZoneOffset.UTC), null);
		when(publication.publishNow(WINDOW, NOW)).thenReturn(Optional.of(decision));

		var response = controller.publish(null);

		assertEquals(200, response.getStatusCode().value());
		assertEquals("CANDIDATES", response.getBody().get("decision"));
		assertEquals("SEL-1", response.getBody().get("selectionId"));
		assertEquals(true, response.getBody().get("delivered"));

		when(publication.publishNow(WINDOW, NOW)).thenReturn(Optional.empty());
		var missing = controller.publish(null);
		assertEquals(404, missing.getStatusCode().value());
		assertEquals(Map.of("error", "BATCH_NOT_FOUND"), missing.getBody());
	}
}
