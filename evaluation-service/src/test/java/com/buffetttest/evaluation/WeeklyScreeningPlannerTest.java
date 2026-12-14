package com.buffetttest.evaluation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** B02-02 → B02-01: the screening result becomes the staged weekly plan. */
class WeeklyScreeningPlannerTest {

	private static final WeeklyEvaluationWindow WINDOW = WeeklyScreeningTest.WINDOW;

	private final EvaluationClients clients = mock(EvaluationClients.class);
	private final EvaluationBatchStore store = mock(EvaluationBatchStore.class);
	private final PreviousWeekCandidates previous = mock(PreviousWeekCandidates.class);
	private final WeeklyScreeningPlanner planner = new WeeklyScreeningPlanner(clients, store, previous);

	@Test
	@SuppressWarnings("unchecked")
	void stagesTheSelectedCompaniesWithTheActualTradingDayAndTheScreeningRecord() {
		var companies = WeeklyScreeningTest.randomUniverse(60, 5);
		companies.add(WeeklyScreeningTest.company("PREV", "21", "GENERAL", Map.of()));
		Map<String, Object> body = WeeklyScreeningTest.body(companies, List.of());
		body.put("priceDate", "2026-12-16"); // Friday holiday moved back to the last trading day by the data service
		when(clients.screeningMetrics(WINDOW)).thenReturn(body);
		when(previous.before(WINDOW)).thenReturn(List.of("PREV"));

		var plan = planner.stage(WINDOW).orElseThrow();

		ArgumentCaptor<Map<String, Object>> record = ArgumentCaptor.forClass(Map.class);
		verify(store).stageWeeklyPlan(eq(plan), record.capture());
		assertEquals("2026-W51", plan.batch().batchId());
		assertEquals(WINDOW.asOf(), plan.batch().asOf());
		assertEquals(List.of(), plan.batch().conditions());
		assertEquals(LocalDate.parse("2026-12-16"), plan.priceDate());
		assertEquals(30, plan.companyIds().size());
		assertEquals("PREV", plan.companyIds().getFirst());
		assertEquals("2026-12-16", record.getValue().get("priceDate"));
		assertEquals(30, ((List<?>) record.getValue().get("selected")).size());
		// The private report shows the name the screening response gave (the ID when it gave none).
		assertEquals("PREV", ((Map<?, ?>) ((List<?>) record.getValue().get("selected")).getFirst()).get("name"));
	}

	@Test
	void stagesAShortPlanWhenFewerThanThirtyAreEligible() {
		List<Map<String, Object>> companies = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			companies.add(WeeklyScreeningTest.company("OK-" + i, "21", "GENERAL", Map.of("PER", 5.0 + i)));
		}
		when(clients.screeningMetrics(WINDOW)).thenReturn(WeeklyScreeningTest.body(companies, List.of()));

		var plan = planner.stage(WINDOW).orElseThrow();

		assertEquals(4, plan.companyIds().size());
		verify(store).stageWeeklyPlan(eq(plan), any());
	}

	@Test
	void registersNoPlanWhenNoCompanyIsEligible() {
		when(clients.screeningMetrics(WINDOW)).thenReturn(WeeklyScreeningTest.body(
				List.of(WeeklyScreeningTest.company("HALT", "21", "GENERAL", Map.of(), 5)), List.of()));

		assertTrue(planner.stage(WINDOW).isEmpty());
		verify(store, never()).stageWeeklyPlan(any(), any());
	}

	@Test
	void aContractViolationRegistersNoPlan() {
		Map<String, Object> body = WeeklyScreeningTest.body(List.of(), List.of());
		body.remove("failed");
		when(clients.screeningMetrics(WINDOW)).thenReturn(body);

		assertThrows(IllegalStateException.class, () -> planner.stage(WINDOW));
		verify(store, never()).stageWeeklyPlan(any(), any());
	}

	@Test
	void batchIdIsTheIsoWeekOfTheEvaluationSunday() {
		assertEquals("2026-W51", WeeklyScreeningPlanner.batchId(WINDOW));
		assertEquals("2027-W01", WeeklyScreeningPlanner.batchId(new WeeklyEvaluationWindow(LocalDate.parse("2027-01-10"))));
		assertEquals("2026-W53", WeeklyScreeningPlanner.batchId(new WeeklyEvaluationWindow(LocalDate.parse("2027-01-03"))));
	}
}
