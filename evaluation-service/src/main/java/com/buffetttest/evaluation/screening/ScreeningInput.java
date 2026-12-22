package com.buffetttest.evaluation.screening;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.buffetttest.evaluation.batch.EvaluationBatch;
import com.buffetttest.evaluation.batch.WeeklyEvaluationWindow;

/**
 * GET /v1/screening-metrics response (decision record §16, §20). A missing metric is reported as
 * value null with a reason; it is kept as null here and never replaced by 0 or an estimate.
 */
public record ScreeningInput(LocalDate priceDate, OffsetDateTime asOf, List<Company> companies, List<Failure> failed) {

	/** Metrics this screening reads. Each must be listed for every company, with a number or null. */
	static final Set<String> METRICS = Set.of("PER", "PBR", "OPERATING_INCOME", "NET_INCOME_TO_OPERATING_INCOME",
			"TOTAL_EQUITY", "DEBT_RATIO", "DEBT_RATIO_CHANGE", "INTEREST_COVERAGE", "ANNUAL_YEARS",
			"PER_NORMALIZED_5Y", "ROIC_5Y_AVG", "OPERATING_MARGIN_5Y_AVG", "OPERATING_MARGIN_RANGE_5Y",
			"OPERATING_MARGIN_PERCENTILE_5Y", "ROE_5Y_AVG", "ROE_RANGE_5Y", "OPERATING_PROFIT_YEARS_5Y",
			"NET_INCOME_POSITIVE_YEARS_5Y", "FCF_POSITIVE_YEARS_5Y", "CFO_TO_NET_INCOME_5Y", "CFO_NEGATIVE_LAST2",
			"OPERATING_MARGIN_CHANGE_YOY", "REVENUE_GROWTH_YOY", "IMPROVED_QUARTERS_4Q", "DECLINED_QUARTERS_4Q",
			"PROFITABLE_QUARTERS_4Q");

	public ScreeningInput {
		companies = List.copyOf(companies);
		failed = List.copyOf(failed);
	}

	record Company(String companyId, String name, String industryDivision, CompanyType companyType, Integer zeroVolumeDays5,
			Map<String, Double> metrics) {

		/** Provisional (see {@link WeeklyScreening}). A surge needs both: the increase in %p and the ratio to the previous fiscal year-end. */
		static final double DEBT_RATIO_SURGE_POINTS = 0.3;
		static final double DEBT_RATIO_SURGE_MULTIPLE = 1.5;
		static final double DEBT_RATIO_SURGE_POINTS_CYCLICAL = 0.2;
		static final double DEBT_RATIO_SURGE_MULTIPLE_CYCLICAL = 1.3;

		Company {
			metrics = Collections.unmodifiableMap(new HashMap<>(metrics));
		}

		Double metric(String metricName) {
			if (!metrics.containsKey(metricName)) {
				throw new IllegalArgumentException("Unknown screening metric " + metricName);
			}
			return metrics.get(metricName);
		}

		/** False when the type is unknown. */
		boolean cyclical() {
			return companyType == CompanyType.CYCLICAL;
		}

		/** Decision record §12 ①–③. A value that cannot be checked is not treated as passing. */
		List<String> commonExclusions() {
			List<String> reasons = new ArrayList<>();
			if (zeroVolumeDays5 == null) {
				reasons.add("TRADING_HALT_UNKNOWN");
			} else if (zeroVolumeDays5 >= 5) {
				reasons.add("TRADING_HALT_SUSPECTED");
			}
			Double years = metric("ANNUAL_YEARS");
			if (years == null) {
				reasons.add("ANNUAL_YEARS_UNKNOWN");
			} else if (years < 3) {
				reasons.add("INSUFFICIENT_ANNUAL_DATA");
			}
			Double equity = metric("TOTAL_EQUITY");
			if (equity == null) {
				reasons.add("TOTAL_EQUITY_UNKNOWN");
			} else if (equity < 0) {
				reasons.add("FULL_CAPITAL_IMPAIRMENT");
			}
			return reasons;
		}

		/** Debt ratio rose by at least the %p threshold and to at least the multiple of the fiscal year-end ratio. */
		boolean debtRatioSurged() {
			boolean cyclical = cyclical();
			double now = metric("DEBT_RATIO");
			double change = metric("DEBT_RATIO_CHANGE");
			double before = now - change;
			double points = cyclical ? DEBT_RATIO_SURGE_POINTS_CYCLICAL : DEBT_RATIO_SURGE_POINTS;
			double multiple = cyclical ? DEBT_RATIO_SURGE_MULTIPLE_CYCLICAL : DEBT_RATIO_SURGE_MULTIPLE;
			return change >= points && (before <= 0 || now / before >= multiple);
		}
	}

	record Failure(String companyId, String reason) {}

	public static ScreeningInput from(Map<String, Object> body, WeeklyEvaluationWindow window) {
		if (body == null) {
			throw violation("empty body");
		}
		LocalDate priceDate;
		try {
			priceDate = LocalDate.parse(text(body.get("priceDate"), "priceDate"));
		} catch (DateTimeParseException ex) {
			throw violation("priceDate is not an ISO date");
		}
		if (priceDate.isAfter(window.requestedPriceDate())) {
			throw violation("priceDate is after the requested Friday");
		}
		if (!EvaluationBatch.sameInstant(body.get("asOf"), window.asOf())) {
			throw violation("asOf does not match the weekly cutoff");
		}
		if (!(body.get("companies") instanceof List<?> rows) || !(body.get("failed") instanceof List<?> failures)) {
			throw violation("companies and failed must be arrays");
		}
		Set<String> seen = new HashSet<>();
		List<Company> companies = new ArrayList<>();
		for (Object row : rows) {
			Company company = company(row);
			if (!seen.add(company.companyId())) {
				throw violation("duplicate companyId " + company.companyId());
			}
			companies.add(company);
		}
		List<Failure> failed = new ArrayList<>();
		for (Object row : failures) {
			if (!(row instanceof Map<?, ?> fields)) {
				throw violation("failed[] entry is not an object");
			}
			String companyId = text(fields.get("companyId"), "failed[].companyId");
			if (!seen.add(companyId)) {
				throw violation("duplicate companyId " + companyId);
			}
			failed.add(new Failure(companyId, fields.get("reason") instanceof String reason ? reason : "reason not given"));
		}
		return new ScreeningInput(priceDate, window.asOf(), companies, failed);
	}

	private static Company company(Object row) {
		if (!(row instanceof Map<?, ?> fields)) {
			throw violation("companies[] entry is not an object");
		}
		String companyId = text(fields.get("companyId"), "companyId");
		String typeName = optionalText(fields.get("companyType"), "companyType");
		CompanyType companyType;
		try {
			companyType = typeName == null ? null : CompanyType.valueOf(typeName);
		} catch (IllegalArgumentException ex) {
			throw violation("unknown companyType " + typeName + " for " + companyId);
		}
		String division = optionalText(fields.get("industryDivision"), "industryDivision");
		if (division != null && !division.matches("\\d{2}")) {
			throw violation("industryDivision must be two digits for " + companyId);
		}
		Integer zeroVolumeDays = switch (fields.get("zeroVolumeDays5")) {
			case null -> null;
			case Number number when number.doubleValue() == number.intValue() && number.intValue() >= 0
					&& number.intValue() <= 5 -> number.intValue();
			default -> throw violation("zeroVolumeDays5 must be 0 to 5 or null for " + companyId);
		};
		if (!(fields.get("screeningMetrics") instanceof List<?> list)) {
			throw violation("screeningMetrics must be an array for " + companyId);
		}
		Map<String, Double> metrics = new HashMap<>();
		for (Object item : list) {
			if (!(item instanceof Map<?, ?> metric) || !(metric.get("name") instanceof String metricName)
					|| !metric.containsKey("value")) {
				throw violation("screeningMetrics entry needs name and value for " + companyId);
			}
			Double value = switch (metric.get("value")) {
				case null -> null;
				case Number number -> number.doubleValue();
				default -> throw violation(metricName + " is not a number for " + companyId);
			};
			if (metrics.containsKey(metricName)) {
				throw violation("duplicate metric " + metricName + " for " + companyId);
			}
			metrics.put(metricName, value);
		}
		if (!metrics.keySet().containsAll(METRICS)) {
			Set<String> absent = new HashSet<>(METRICS);
			absent.removeAll(metrics.keySet());
			throw violation("metrics not listed for " + companyId + ": " + absent);
		}
		String name = fields.get("name") instanceof String text ? text : companyId;
		return new Company(companyId, name, division, companyType, zeroVolumeDays, metrics);
	}

	private static String text(Object value, String field) {
		if (!(value instanceof String text) || text.isBlank()) {
			throw violation(field + " is required");
		}
		return text;
	}

	private static String optionalText(Object value, String field) {
		return value == null ? null : text(value, field);
	}

	private static IllegalStateException violation(String detail) {
		return new IllegalStateException("Screening metrics contract violation: " + detail);
	}
}
