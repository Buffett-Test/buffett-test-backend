package com.buffetttest.evaluation;

import java.util.List;

import org.springframework.stereotype.Component;

/**
 * Last week's published candidates (decision record §12: at most 3, included again every week).
 * The published-candidate record belongs to the B03/B04 publication flow, which does not exist yet,
 * so this returns no candidates until that record is connected here.
 */
@Component
class PreviousWeekCandidates {

	List<String> before(WeeklyEvaluationWindow window) {
		return List.of();
	}
}
