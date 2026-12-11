package com.buffetttest.evaluation;

import java.time.temporal.IsoFields;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** B02-02: screening metrics → pre-screening → weekly plan registered for the B02-01 claim. */
@Service
class WeeklyScreeningPlanner {

	private static final Logger log = LoggerFactory.getLogger(WeeklyScreeningPlanner.class);

	private final EvaluationClients clients;
	private final EvaluationBatchStore store;
	private final PreviousWeekCandidates previousCandidates;

	WeeklyScreeningPlanner(EvaluationClients clients, EvaluationBatchStore store, PreviousWeekCandidates previousCandidates) {
		this.clients = clients;
		this.store = store;
		this.previousCandidates = previousCandidates;
	}

	Optional<WeeklyEvaluationPlan> stage(WeeklyEvaluationWindow window) {
		ScreeningInput input = ScreeningInput.from(clients.screeningMetrics(window), window);
		WeeklyScreening.Result result = WeeklyScreening.select(input, previousCandidates.before(window));
		String batchId = batchId(window);
		if (result.selected().isEmpty()) {
			log.warn("Weekly screening {} found no eligible company (companies={}, dataFailed={}, commonExclusions={})",
					batchId, input.companies().size(), input.failed().size(), result.commonExclusions().size());
			return Optional.empty();
		}
		// Weekly batches carry no approval conditions (team decision 2026-12-11); contract v2 treats this as "none".
		var plan = new WeeklyEvaluationPlan(new EvaluationBatch(batchId, window.asOf(), List.of()), window,
				input.priceDate(), result.companyIds());
		store.stageWeeklyPlan(plan, result.record());
		log.info("Weekly screening {}: priceDate={}, selected={}, shortfall={}, previousExcluded={}",
				batchId, input.priceDate(), result.selected().size(), result.shortfall(), result.previousExcluded().keySet());
		return Optional.of(plan);
	}

	/** ISO week of the evaluation Sunday, e.g. 2026-W51 for 2026-12-20 (architecture examples). */
	static String batchId(WeeklyEvaluationWindow window) {
		var sunday = window.evaluationSunday();
		return "%d-W%02d".formatted(sunday.get(IsoFields.WEEK_BASED_YEAR), sunday.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
	}
}
