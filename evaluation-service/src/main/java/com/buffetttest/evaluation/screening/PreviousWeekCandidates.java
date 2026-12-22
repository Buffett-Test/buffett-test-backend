package com.buffetttest.evaluation.screening;

import java.util.List;

import org.springframework.stereotype.Component;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;
import com.buffetttest.evaluation.publication.PublicationRecords;

/**
 * Last week's candidates (decision record §12: at most 3, included again every week): the candidates of the previous
 * batch's publication decision when it was {@code CANDIDATES}, whatever happened on Telegram (decision record §30).
 */
@Component
public class PreviousWeekCandidates {

	private final PublicationRecords records;

	public PreviousWeekCandidates(PublicationRecords records) {
		this.records = records;
	}

	public List<String> before(WeeklyEvaluationWindow window) {
		return records.candidates(window.evaluationAt().minusWeeks(1));
	}
}
