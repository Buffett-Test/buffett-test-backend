package com.buffetttest.data.ecos;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Period;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.buffetttest.data.krx.PriceHistory;


/** ECOS 관측 → 스냅샷 macroIndicators 항목. 결정 기록 11절의 다섯 지표 */
final class Macro {

	/**
	 * cycle: D(YYYYMMDD)·M(YYYYMM)·Q(YYYYQn). unit: PERCENT는 소수 비율로 바꾼다.
	 * lag: 관측 기간이 끝난 다음 날부터 공개된 것으로 볼 때까지. ECOS 응답에 발표일이 없어 실제 발표 일정보다 이르지 않게 잡는다(결정 기록 53절)
	 */
	record Series(String key, String stat, String cycle, String item, String name, String unit, Period lag) {}

	static final List<Series> SERIES = List.of(
			new Series("BASE_RATE", "722Y001", "M", "0101000", "기준금리", "PERCENT", Period.ZERO),
			new Series("KTB_3Y", "817Y002", "D", "010200000", "국고채 3년 금리", "PERCENT", Period.ZERO),
			new Series("USD_KRW", "731Y001", "D", "0000001", "원/달러 환율", "KRW_PER_USD", Period.ZERO),
			new Series("CPI", "901Y009", "M", "0", "소비자물가 상승률(전년 동월 대비)", "INDEX_YOY", Period.ofDays(6)), // 다음 달 2~6일 발표
			new Series("GDP_QOQ", "200Y102", "Q", "10111", "GDP 성장률(실질, 계절조정 전기비)", "PERCENT", Period.ofMonths(1))); // 속보는 다음 달 하순 발표

	private Macro() {}

	static LocalDate periodEnd(String cycle, String time) {
		return switch (cycle) {
			case "D" -> LocalDate.parse(time, DateTimeFormatter.BASIC_ISO_DATE);
			case "M" -> YearMonth.of(Integer.parseInt(time.substring(0, 4)), Integer.parseInt(time.substring(4, 6))).atEndOfMonth();
			default -> YearMonth.of(Integer.parseInt(time.substring(0, 4)), (time.charAt(5) - '0') * 3).atEndOfMonth();
		};
	}

	static String label(String cycle, String time) {
		return switch (cycle) {
			case "D" -> periodEnd(cycle, time).toString();
			case "M" -> time.substring(0, 4) + "-" + time.substring(4, 6);
			default -> time;
		};
	}

	/** 그 관측이 공개된 것으로 보는 날(00:00 KST) */
	private static LocalDate released(Series s, String time) {
		return periodEnd(s.cycle(), time).plusDays(1).plus(s.lag());
	}

	static String availableBy(Series s, String time) {
		return released(s, time) + "T00:00:00+09:00";
	}

	/** 기준일까지 공개된 관측. 마감 뒤에 받은 응답에는 아직 공개 전이던 값도 들어 있다 */
	static List<Map<String, String>> released(Series s, List<Map<String, String>> rows, LocalDate asOf) {
		return valid(rows).stream().filter(r -> !released(s, r.get("TIME")).isAfter(asOf)).toList();
	}

	/** 기준일(asOf 날짜)까지 공개된 관측 중 가장 최근 값. 시리즈가 없거나 계산할 수 없으면 그 항목은 뺀다 */
	static List<Map<String, Object>> items(Map<String, List<Map<String, String>>> got, LocalDate asOf) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Series s : SERIES) {
			List<Map<String, String>> rows = released(s, got.getOrDefault(s.key(), List.of()), asOf);
			if (rows.isEmpty()) {
				continue;
			}
			Map<String, String> last = rows.getLast();
			BigDecimal value = value(s, last, rows);
			if (value == null) {
				continue;
			}
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("name", s.name());
			item.put("value", value);
			item.put("unit", unit(s));
			item.put("period", label(s.cycle(), last.get("TIME")));
			out.add(item);
		}
		return out;
	}

	/** 공개 영역 시장 흐름: 기준일 전에 끝난 최근 1년 관측. 값이 없는 지표도 빈 points로 남긴다 */
	static List<Map<String, Object>> history(Map<String, List<Map<String, String>>> got, LocalDate asOf) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Series s : SERIES) {
			List<Map<String, String>> rows = valid(got.getOrDefault(s.key(), List.of()));
			List<Map<String, Object>> points = new ArrayList<>();
			for (Map<String, String> r : rows) {
				LocalDate end = periodEnd(s.cycle(), r.get("TIME"));
				BigDecimal v = end.isBefore(asOf) && !end.isBefore(asOf.minusYears(1)) ? value(s, r, rows) : null;
				if (v != null) {
					points.add(Map.of("period", label(s.cycle(), r.get("TIME")), "value", v));
				}
			}
			out.add(Map.of("key", s.key(), "name", s.name(), "unit", unit(s), "points", points));
		}
		return out;
	}

	private static List<Map<String, String>> valid(List<Map<String, String>> rows) {
		return rows.stream().filter(r -> r.get("DATA_VALUE") != null && !r.get("DATA_VALUE").isBlank())
				.sorted((a, b) -> a.get("TIME").compareTo(b.get("TIME"))).toList();
	}

	private static String unit(Series s) {
		return s.unit().equals("PERCENT") || s.unit().equals("INDEX_YOY") ? "RATIO" : s.unit();
	}

	/** 한 관측의 값. 퍼센트는 소수, 지수는 전년 같은 시점 대비 상승률(없으면 null) */
	private static BigDecimal value(Series s, Map<String, String> r, List<Map<String, String>> rows) {
		BigDecimal v = new BigDecimal(r.get("DATA_VALUE"));
		BigDecimal value = switch (s.unit()) {
			case "PERCENT" -> v.movePointLeft(2).stripTrailingZeros();
			case "INDEX_YOY" -> {
				String yearAgo = (Integer.parseInt(r.get("TIME").substring(0, 4)) - 1) + r.get("TIME").substring(4);
				BigDecimal prev = rows.stream().filter(x -> x.get("TIME").equals(yearAgo)).map(x -> new BigDecimal(x.get("DATA_VALUE")))
						.findFirst().orElse(null);
				yield prev == null ? null : PriceHistory.ratio(v.doubleValue() / prev.doubleValue() - 1);
			}
			default -> v.stripTrailingZeros();
		};
		return value == null || value.scale() >= 0 ? value : value.setScale(0);
	}
}
