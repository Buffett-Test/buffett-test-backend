package com.buffetttest.evaluation;

import java.util.List;

import org.springframework.stereotype.Component;

/**
 * Last week's candidates (decision record §12: at most 3, included again every week): the candidates of the previous
 * batch's publication decision when it was {@code CANDIDATES}, whatever happened on Telegram (decision record §30).
 */
@Component
class PreviousWeekCandidates {

	private final PublicationRecords records;

	PreviousWeekCandidates(PublicationRecords records) {
		this.records = records;
	}

	List<String> before(WeeklyEvaluationWindow window) {
		return records.candidates(window.evaluationAt().minusWeeks(1));
	}
}
