package com.buffetttest.evaluation.screening;

import java.util.List;

/** The data service's company type (decision record §26): it picks the metrics and guards a company is screened by. */
enum CompanyType {
	GENERAL, CYCLICAL, BANK_INSURANCE, CAPITAL_MARKETS, HOLDING;

	/** Banks, insurers and capital-markets firms: no debt-ratio guard, no revenue line. */
	boolean financial() {
		return this == BANK_INSURANCE || this == CAPITAL_MARKETS;
	}

	/** Financial and holding companies are judged on ROE instead of ROIC (first version). */
	boolean qualityOnRoe() {
		return financial() || this == HOLDING;
	}

	List<String> valuationMetrics() {
		return switch (this) {
			case BANK_INSURANCE, CAPITAL_MARKETS, HOLDING -> List.of("PBR");
			case CYCLICAL -> List.of("PER_NORMALIZED_5Y", "PBR");
			case GENERAL -> List.of("PER");
		};
	}

	/**
	 * Growth correction (C) stands in for forward PER (§12): revenue growth of the latest quarter together
	 * with the number of the last 4 quarters whose operating income grew. Financial companies have no
	 * revenue line and use the improved quarters only.
	 */
	List<String> growthMetrics() {
		return financial() ? List.of("IMPROVED_QUARTERS_4Q") : List.of("REVENUE_GROWTH_YOY", "IMPROVED_QUARTERS_4Q");
	}
}
