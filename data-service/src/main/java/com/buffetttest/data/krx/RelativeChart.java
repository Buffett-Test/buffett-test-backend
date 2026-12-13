package com.buffetttest.data.krx;

import static com.buffetttest.data.krx.PriceHistory.ratio;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.buffetttest.data.krx.PriceHistory.Day;

/**
 * 리포트의 시장 대비 움직임(결정 기록 32절, 웹 화면 설계 4-1). 시장 평균(같은 시장 구성종목 동일가중, 해당 종목 제외)을 기준선으로
 * 종목 선과 섹터 평균 선(같은 1위 라벨, 해당 종목 제외)을 시작일 1로 둔 비율로 낸다. 시세 자체는 내보내지 않는다
 */
public final class RelativeChart {

	static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;
	/** 섹터 선을 그리는 최소 다른 종목 수(결정 기록 32절: 섹터 6개 이상) */
	static final int MIN_OTHERS = 5;

	private RelativeChart() {}

	/** hist는 종목별 과거 → priceDate 순 시세. 최근 1년을 주 단위(주마다 마지막 거래일)로 찍는다 */
	public static Map<String, Object> build(String stock, Map<String, List<Day>> hist, Map<String, String> marketOf,
			Map<String, String> sectorOf, String priceDate) {
		List<Day> own = hist.getOrDefault(stock, List.of());
		if (own.isEmpty() || !own.getLast().date().equals(priceDate)) {
			throw new IllegalArgumentException("기준일의 시세가 없음: " + stock + " " + priceDate);
		}
		String from = LocalDate.parse(priceDate, YMD).minusYears(1).format(YMD);
		Map<Integer, String> lastOfWeek = new TreeMap<>();
		for (Day d : own) {
			if (d.date().compareTo(from) >= 0) {
				LocalDate day = LocalDate.parse(d.date(), YMD);
				lastOfWeek.put(day.get(IsoFields.WEEK_BASED_YEAR) * 100 + day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR), d.date());
			}
		}
		List<String> dates = new ArrayList<>(lastOfWeek.values());
		String base = dates.getFirst();

		String market = marketOf.get(stock);
		String sector = sectorOf.get(stock);
		Map<String, TreeMap<String, Double>> adj = new LinkedHashMap<>();
		hist.forEach((code, days) -> {
			if (!days.isEmpty() && days.getFirst().date().compareTo(base) <= 0) {
				TreeMap<String, Double> m = new TreeMap<>();
				List<Double> a = PriceHistory.adjusted(days);
				for (int i = 0; i < days.size(); i++) {
					m.put(days.get(i).date(), a.get(i));
				}
				adj.put(code, m);
			}
		});
		List<String> marketMembers = adj.keySet().stream().filter(c -> !c.equals(stock) && market.equals(marketOf.get(c))).toList();
		List<String> sectorMembers = adj.keySet().stream().filter(c -> !c.equals(stock) && sector != null && sector.equals(sectorOf.get(c))).toList();
		boolean drawSector = sector != null && !sector.equals("기타") && sectorMembers.size() >= MIN_OTHERS;
		if (marketMembers.isEmpty()) {
			throw new IllegalArgumentException("시장 평균을 낼 종목이 없음: " + market);
		}

		List<Map<String, Object>> points = new ArrayList<>();
		for (String d : dates) {
			double m = average(adj, marketMembers, base, d);
			Map<String, Object> p = new LinkedHashMap<>();
			p.put("date", LocalDate.parse(d, YMD).toString());
			p.put("stock", ratio(growth(adj.get(stock), base, d) / m));
			if (drawSector) {
				p.put("sector", ratio(average(adj, sectorMembers, base, d) / m));
			}
			points.add(p);
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("baseline", "시장 평균");
		out.put("market", market);
		out.put("sector", drawSector ? sector : null);
		out.put("from", LocalDate.parse(base, YMD).toString());
		out.put("to", LocalDate.parse(priceDate, YMD).toString());
		out.put("points", points);
		return out;
	}

	/** 시작일 대비 수정종가 배율. 그날 시세가 없으면(거래정지 등) 직전 값 */
	static double growth(TreeMap<String, Double> a, String base, String d) {
		return a.floorEntry(d).getValue() / a.floorEntry(base).getValue();
	}

	static double average(Map<String, TreeMap<String, Double>> adj, List<String> members, String base, String d) {
		return members.stream().mapToDouble(c -> growth(adj.get(c), base, d)).average().orElseThrow();
	}
}
