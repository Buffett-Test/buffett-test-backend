package com.buffetttest.evaluation;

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
	private final WeeklyAdminController controller = new WeeklyAdminController(scheduler, publication,
			Clock.fixed(NOW, ZoneOffset.UTC), background::add);

	@Test
	void evaluateDefaultsToTheComingSundayAndRunsTheWeekInTheBackground() {
		when(scheduler.claimNow(WINDOW, NOW)).thenReturn(Optional.of(PLAN));

		var response = controller.evaluate(null);

		assertEquals(202, response.getStatusCode().value());
		assertEquals(Map.of("batchId", "2026-W51", "asOf", "2026-12-19T09:00+09:00", "priceDate", "2026-12-18",
				"companies", 2), response.getBody());
		verify(scheduler, never()).dispatch(any(), any());
		assertEquals(1, background.size());
		background.getFirst().run();
		// Manual runs collect until a day after the start, like Sunday 09:00 to Monday 09:00 (decision record §45).
		verify(scheduler).dispatch(PLAN, NOW.plus(java.time.Duration.ofDays(1)));
	}

	@Test
	void aWeekAlreadyRunOrWithoutTargetsIsNotStartedAgain() {
		when(scheduler.claimNow(eq(WINDOW), any())).thenReturn(Optional.empty());

		var response = controller.evaluate(LocalDate.parse("2026-12-20"));

		assertEquals(409, response.getStatusCode().value());
		assertEquals(List.of(), background);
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
		assertEquals(404, controller.publish(null).getStatusCode().value());
	}
}
