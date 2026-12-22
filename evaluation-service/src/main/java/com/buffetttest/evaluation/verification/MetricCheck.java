package com.buffetttest.evaluation.verification;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

/**
 * Compares one Small common metric with the pinned snapshot (decision record §27). The reference is the provided
 * {@code valuation.annualMetrics} value; when it is null the metric is recomputed from the same snapshot components.
 * Values are compared after rounding to two decimals, ratios as percentages, so only rounding differences pass. A
 * different period, unit or scope also fails. An FCF yield under a definition without intangible investment (snapshots
 * made before the data service added it) is not the standard one and is left out of the comparison.
 */
final class MetricCheck {

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private MetricCheck() {}

	/** Why the metric does not match the snapshot, or null when it does or is reported as not available. */
	static String mismatch(Map<?, ?> metric, Map<String, Object> snapshot) {
		String name = (String) metric.get("name");
		if ("NOT_AVAILABLE".equals(metric.get("valueType"))) {
			return null;
		}
		Map<?, ?> provided = provided(snapshot, name);
		String period = (String) metric.get("period");
		if (provided != null) {
			String expectedUnit = "%".equals(SmallResultCheck.METRIC_UNITS.get(name)) ? "RATIO" : "MULTIPLE";
			if (!expectedUnit.equals(provided.get("unit"))) {
				return "제공 지표의 단위가 " + expectedUnit + "가 아님";
			}
			if (provided.get("period") instanceof String providedPeriod && !providedPeriod.equals(period)) {
				return "기간 " + period + "가 제공값의 기간 " + providedPeriod + "와 다름";
			}
			if (provided.get("scope") instanceof String scope
					&& !(metric.get("scope") instanceof String reported && reported.strip().equals(scope.strip()))) {
				return "범위가 제공값의 범위(" + scope + ")와 다름";
			}
		}
		if ("FCF_YIELD".equals(name) && !(provided != null && provided.get("formula") instanceof String formula
				&& formula.contains("무형"))) {
			return null;
		}
		BigDecimal expected;
		if (provided != null && provided.get("value") instanceof Number value) {
			expected = BigDecimal.valueOf(value.doubleValue());
			if ("RATIO".equals(provided.get("unit"))) {
				expected = expected.multiply(HUNDRED);
			}
		} else {
			expected = recompute(name, period, snapshot);
			if (expected == null) {
				return "제공값이 없고 같은 구성 항목으로 다시 계산할 수 없는데 값을 냄";
			}
		}
		BigDecimal reported = BigDecimal.valueOf(((Number) metric.get("value")).doubleValue());
		if (round(reported).compareTo(round(expected)) != 0) {
			return "값 " + round(reported).toPlainString() + "가 스냅샷 기준 " + round(expected).toPlainString()
					+ "와 다름(소수 둘째 자리)";
		}
		return null;
	}

	private static Map<?, ?> provided(Map<String, Object> snapshot, String name) {
		if (SmallResultCheck.at(snapshot, "/sections/valuation/annualMetrics") instanceof List<?> metrics) {
			for (Object item : metrics) {
				if (item instanceof Map<?, ?> metric && name.equals(metric.get("name"))) {
					return metric;
				}
			}
		}
		return null;
	}

	/**
	 * Decision record §16 formulas on the pinned snapshot: PER and PBR from the market cap and the fiscal-year
	 * controlling net income or closing equity, ROE from the net income over the average of opening and closing
	 * equity, FCF yield from the fiscal-year operating cash flow less tangible and intangible investment (which may be
	 * negative) over the market cap.
	 */
	private static BigDecimal recompute(String name, String period, Map<String, Object> snapshot) {
		if (period == null || !period.matches("FY[0-9]{4}")) {
			return null;
		}
		Map<?, ?> year = fiscalYear(snapshot, period);
		BigDecimal marketCap = positive(SmallResultCheck.at(snapshot, "/sections/valuation/marketCap"));
		BigDecimal income = year == null ? null : positive(year.get("netIncomeControlling"));
		BigDecimal equity = year == null ? null : positive(year.get("equityControlling"));
		return switch (name) {
			case "PER" -> marketCap == null || income == null ? null : divide(marketCap, income);
			case "PBR" -> marketCap == null || equity == null ? null : divide(marketCap, equity);
			case "ROE" -> {
				Map<?, ?> prior = fiscalYear(snapshot, "FY" + (Integer.parseInt(period.substring(2)) - 1));
				BigDecimal opening = prior == null ? null : positive(prior.get("equityControlling"));
				yield income == null || equity == null || opening == null ? null
						: divide(income.multiply(HUNDRED), opening.add(equity).divide(BigDecimal.TWO));
			}
			case "FCF_YIELD" -> {
				BigDecimal cfo = year == null ? null : number(year.get("cfo"));
				BigDecimal capex = year == null ? null : number(year.get("capex"));
				yield marketCap == null || cfo == null || capex == null ? null
						: divide(cfo.subtract(capex).multiply(HUNDRED), marketCap);
			}
			default -> null;
		};
	}

	private static Map<?, ?> fiscalYear(Map<String, Object> snapshot, String period) {
		if (SmallResultCheck.at(snapshot, "/sections/coreFinancials/rows") instanceof List<?> rows) {
			for (Object item : rows) {
				if (item instanceof Map<?, ?> row && "FY".equals(row.get("periodType")) && period.equals(row.get("period"))) {
					return row;
				}
			}
		}
		return null;
	}

	private static BigDecimal number(Object value) {
		return value instanceof Number number ? new BigDecimal(number.toString()) : null;
	}

	private static BigDecimal positive(Object value) {
		return value instanceof Number number && number.doubleValue() > 0 ? new BigDecimal(number.toString()) : null;
	}

	private static BigDecimal divide(BigDecimal dividend, BigDecimal divisor) {
		return dividend.divide(divisor, 10, RoundingMode.HALF_UP);
	}

	private static BigDecimal round(BigDecimal value) {
		return value.setScale(2, RoundingMode.HALF_UP);
	}
}
