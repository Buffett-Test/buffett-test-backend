package com.buffetttest.data.krx;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.ToIntBiFunction;

/**
 * KRX 일별 시세 → 스냅샷 priceHistory 절. prices.py의 규칙을 옮겼다.
 * 수정종가는 그날의 기준가(종가 − 대비)를 이어 붙여 분할·증자 등을 보정한다. 현금배당은 반영하지 않는다.
 */
public final class PriceHistory {

	/** date는 YYYYMMDD */
	public record Day(String date, long close, long change, long volume, long listShares) {}

	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

	private PriceHistory() {}

	/** 과거 → 기준일 순 수정종가. 기준일 값은 실제 종가와 같다 */
	public static List<Double> adjusted(List<Day> h) {
		double[] adj = new double[h.size()];
		adj[h.size() - 1] = h.getLast().close();
		for (int i = h.size() - 1; i > 0; i--) {
			Day d = h.get(i);
			adj[i - 1] = adj[i] * (d.close() - d.change()) / d.close();
		}
		List<Double> out = new ArrayList<>();
		for (double a : adj) {
			out.add(a);
		}
		return out;
	}

	/** 그날의 기준가 ÷ 전 거래일 종가. 분할·병합·무상증자·감자 등이 없으면 1 */
	private static double factor(Day previous, Day day) {
		return (double) (day.close() - day.change()) / previous.close();
	}

	/**
	 * date(yyyyMMdd) 뒤에 보유 주식 수가 달라졌을 만큼 기준가가 바뀐 날(액면분할·병합·무상증자·감자)이 있는지. h는 과거 → 최근 순.
	 * ponytail: 2% 이하는 소규모 유상증자로 보고 넘긴다. 큰 유상증자도 걸리지만 시세만으로는 무상증자와 나눌 수 없다
	 */
	public static boolean sharesChangedAfter(List<Day> h, String date) {
		for (int i = 1; i < h.size(); i++) {
			if (h.get(i).date().compareTo(date) > 0 && Math.abs(factor(h.get(i - 1), h.get(i)) - 1) > 0.02) {
				return true;
			}
		}
		return false;
	}

	/** 소수 6자리 반올림. 스냅샷 해시 규칙대로 지수 표기(3E+1) 없이 끝자리 0만 뗀다 */
	public static BigDecimal ratio(double v) {
		BigDecimal b = BigDecimal.valueOf(v).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros();
		return b.scale() < 0 ? b.setScale(0) : b;
	}

	/** h는 과거 → priceDate 순이고 마지막 날이 priceDate여야 한다 */
	public static Map<String, Object> section(List<Day> h, String priceDate) {
		if (h.isEmpty() || !h.getLast().date().equals(priceDate)) {
			throw new IllegalArgumentException("기준일의 KRX 시세가 없음: " + priceDate);
		}
		List<Double> adj = adjusted(h);
		LocalDate base = LocalDate.parse(priceDate, YMD);
		Function<Integer, String> before = months -> base.minusMonths(months).format(YMD);

		List<Map<String, Object>> adjustments = new ArrayList<>();
		for (int i = 1; i < h.size(); i++) {
			double factor = factor(h.get(i - 1), h.get(i));
			if (Math.abs(factor - 1) > 0.001) {
				adjustments.add(Map.of("date", LocalDate.parse(h.get(i).date(), YMD).toString(), "factor", ratio(factor)));
			}
		}

		Map<String, Object> returns = new LinkedHashMap<>();
		for (var e : Map.of("m1", 1, "m3", 3, "m6", 6, "y1", 12, "y3", 36, "y5", 60).entrySet().stream()
				.sorted(Map.Entry.comparingByValue()).toList()) {
			Double past = null;
			for (int i = 0; i < h.size() && h.get(i).date().compareTo(before.apply(e.getValue())) <= 0; i++) {
				past = adj.get(i);
			}
			returns.put(e.getKey(), past == null ? null : ratio(adj.getLast() / past - 1));
		}

		Map<String, Object> volatility = new LinkedHashMap<>();
		for (var e : List.of(Map.entry("y1", 12), Map.entry("y5", 60))) {
			List<Double> r = h.stream().filter(d -> d.date().compareTo(before.apply(e.getValue())) > 0)
					.map(d -> Math.log((double) d.close() / (d.close() - d.change()))).toList();
			volatility.put(e.getKey(), r.size() > 20 ? ratio(stdev(r) * Math.sqrt(252)) : null);
		}

		double high = Double.NEGATIVE_INFINITY, low = Double.POSITIVE_INFINITY;
		for (int i = 0; i < h.size(); i++) {
			if (h.get(i).date().compareTo(before.apply(60)) > 0) {
				high = Math.max(high, adj.get(i));
				low = Math.min(low, adj.get(i));
			}
		}
		List<Double> turnover = h.stream().map(d -> (double) d.volume() / d.listShares()).toList();
		List<Double> year = new ArrayList<>();
		for (int i = 0; i < h.size(); i++) {
			if (h.get(i).date().compareTo(before.apply(12)) > 0) {
				year.add(turnover.get(i));
			}
		}
		double yearMean = mean(year);

		Map<String, Object> out = new LinkedHashMap<>();
		out.put("returns", returns);
		out.put("volatility", volatility);
		out.put("fromHigh5y", ratio(adj.getLast() / high - 1));
		out.put("fromLow5y", ratio(adj.getLast() / low - 1));
		out.put("relativeVolume", yearMean == 0 ? null : ratio(mean(turnover.subList(Math.max(0, h.size() - 20), h.size())) / yearMean));
		out.put("adjustments", adjustments);
		// 사전 선별 제외 조건 ①(최근 5영업일 연속 거래량 0) 판정용
		out.put("zeroVolumeDays5", h.subList(Math.max(0, h.size() - 5), h.size()).stream().filter(d -> d.volume() == 0).count());
		return out;
	}

	/**
	 * 사전 선별 제외 조건 ①(최근 5영업일 연속 거래량 0) 판정값. 5년 구간이 비어 있어도 최근 5거래일만 다 받았으면 판정한다.
	 * h는 과거 → priceDate 순. missingDays(from, to)는 그 구간에서 시세를 받지 않은 평일 수.
	 * 5거래일이 안 쌓였거나 기준일 시세가 없거나 그 구간에 받지 않은 평일이 있으면 null(판정 불가)
	 */
	public static Long zeroVolumeDays5(List<Day> h, String priceDate, ToIntBiFunction<LocalDate, LocalDate> missingDays) {
		if (h.size() < 5 || !h.getLast().date().equals(priceDate)) {
			return null;
		}
		List<Day> recent = h.subList(h.size() - 5, h.size());
		if (missingDays.applyAsInt(LocalDate.parse(recent.getFirst().date(), YMD), LocalDate.parse(priceDate, YMD)) > 0) {
			return null;
		}
		return recent.stream().filter(d -> d.volume() == 0).count();
	}

	private static double mean(List<Double> v) {
		return v.stream().mapToDouble(Double::doubleValue).average().orElse(0);
	}

	private static double stdev(List<Double> v) {
		double m = mean(v), s = 0;
		for (double x : v) {
			s += (x - m) * (x - m);
		}
		return Math.sqrt(s / (v.size() - 1));
	}
}
