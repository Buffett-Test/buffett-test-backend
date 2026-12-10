package com.buffetttest.data.ecos;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.buffetttest.data.krx.PriceHistory;

/** ECOS 관측 → 스냅샷 macroIndicators 항목. 결정 기록 11절의 다섯 지표 */
final class Macro {

	/** cycle: D(YYYYMMDD)·M(YYYYMM)·Q(YYYYQn). unit: PERCENT는 소수 비율로 바꾼다 */
	record Series(String key, String stat, String cycle, String item, String name, String unit) {}

	static final List<Series> SERIES = List.of(
			new Series("BASE_RATE", "722Y001", "M", "0101000", "기준금리", "PERCENT"),
			new Series("KTB_3Y", "817Y002", "D", "010200000", "국고채 3년 금리", "PERCENT"),
			new Series("USD_KRW", "731Y001", "D", "0000001", "원/달러 환율", "KRW_PER_USD"),
			new Series("CPI", "901Y009", "M", "0", "소비자물가 상승률(전년 동월 대비)", "INDEX_YOY"),
			new Series("GDP_QOQ", "200Y102", "Q", "10111", "GDP 성장률(실질, 계절조정 전기비)", "PERCENT"));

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

	/** 기준일(asOf 날짜) 전에 끝난 관측 중 가장 최근 값. 시리즈가 없거나 계산할 수 없으면 그 항목은 뺀다 */
	static List<Map<String, Object>> items(Map<String, List<Map<String, String>>> got, LocalDate asOf) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Series s : SERIES) {
			List<Map<String, String>> rows = got.getOrDefault(s.key(), List.of()).stream()
					.filter(r -> r.get("DATA_VALUE") != null && !r.get("DATA_VALUE").isBlank())
					.filter(r -> periodEnd(s.cycle(), r.get("TIME")).isBefore(asOf))
					.sorted((a, b) -> a.get("TIME").compareTo(b.get("TIME"))).toList();
			if (rows.isEmpty()) {
				continue;
			}
			Map<String, String> last = rows.getLast();
			BigDecimal v = new BigDecimal(last.get("DATA_VALUE"));
			BigDecimal value;
			String unit = "RATIO";
			switch (s.unit()) {
				case "PERCENT" -> value = v.movePointLeft(2).stripTrailingZeros();
				case "INDEX_YOY" -> {
					String yearAgo = (Integer.parseInt(last.get("TIME").substring(0, 4)) - 1) + last.get("TIME").substring(4);
					BigDecimal prev = rows.stream().filter(r -> r.get("TIME").equals(yearAgo)).map(r -> new BigDecimal(r.get("DATA_VALUE")))
							.findFirst().orElse(null);
					if (prev == null) {
						continue;
					}
					value = PriceHistory.ratio(v.doubleValue() / prev.doubleValue() - 1);
				}
				default -> {
					value = v.stripTrailingZeros();
					unit = s.unit();
				}
			}
			Map<String, Object> item = new LinkedHashMap<>();
			item.put("name", s.name());
			item.put("value", value.scale() < 0 ? value.setScale(0) : value);
			item.put("unit", unit);
			item.put("period", label(s.cycle(), last.get("TIME")));
			out.add(item);
		}
		return out;
	}
}
