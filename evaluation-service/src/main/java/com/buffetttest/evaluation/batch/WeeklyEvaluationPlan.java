package com.buffetttest.evaluation.batch;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;

public record WeeklyEvaluationPlan(EvaluationBatch batch, WeeklyEvaluationWindow window, LocalDate priceDate,
		List<String> companyIds) {

	public WeeklyEvaluationPlan {
		companyIds = List.copyOf(companyIds);
		if (!batch.asOf().isEqual(window.asOf()) || priceDate.isAfter(window.requestedPriceDate())) {
			throw new IllegalArgumentException("Evaluation plan must use the weekly cutoff and trading day");
		}
		if (companyIds.isEmpty() || companyIds.size() > 30 || companyIds.stream().anyMatch(String::isBlank)
				|| new HashSet<>(companyIds).size() != companyIds.size()) {
			throw new IllegalArgumentException("Evaluation plan requires 1 to 30 distinct selected companies");
		}
	}
}
