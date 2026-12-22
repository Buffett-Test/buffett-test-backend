package com.buffetttest.data.outlook;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.w3c.dom.Element;

/** 관세청 수출: 10일 단위 주요 품목과 품목별 월간 확정치(공공데이터포털, 결정 기록 39절). 키가 없으면 건너뛴다 */
final class CustomsExports implements OutlookSource {

	static final String PAGE = "https://tradedata.go.kr";

	/** 응답 열 순서(itemUsdAmt01~10) */
	private static final List<String> TEN_DAY_ITEMS = List.of("반도체", "철강제품", "승용차", "석유제품", "무선통신기기", "선박", "자동차부품", "컴퓨터주변기기", "정밀기기", "가전제품");

	private final DataPortal portal;
	private final OutlookArchive archive;

	CustomsExports(DataPortal portal, OutlookArchive archive) {
		this.portal = portal;
		this.archive = archive;
	}

	@Override
	public List<OutlookQuery> queries(Sector sector, Window w) {
		if (!portal.available()) {
			return List.of();
		}
		List<OutlookQuery> out = new ArrayList<>();
		if (!sector.tenDayExports().isEmpty()) {
			LocalDate to = LocalDate.parse(w.to());
			String end = to.toString().substring(0, 7).replace("-", ""), start = to.minusYears(1).toString().substring(0, 7).replace("-", "");
			out.add(new OutlookQuery("KR_CUSTOMS_EXPORT", portal.call("/1220000/prlstMmUtPrviExpAcrs/getPrlstMmUtPrviExpAcrs",
					"&strtYymm=" + start + "&endYymm=" + end + "&asOf=" + w.to()), body -> tenDayExports(body, sector.tenDayExports(), w), 3)); // 구간 끝+2일 공개로 보고 다음 날부터 쓴다
		}
		String month = hsMonth(w), lastYear = String.valueOf(Integer.parseInt(month) - 100);
		// 조회 기간이 1년 이내라 그 달과 전년 같은 달을 따로 받는다. 전년 응답은 출처에 넣지 않고 비교에만 쓴다
		sector.monthlyExports().forEach(hs -> out.add(new OutlookQuery("KR_CUSTOMS_EXPORT", monthly(hs, month),
				body -> hsExport(body, archive.fetch(monthly(hs, lastYear)).body(), hs, month))));
		return out;
	}

	private OutlookCall monthly(Sector.Hs hs, String month) {
		return portal.call("/1220000/Itemtrade/getItemtradeList", "&hsSgn=" + hs.code() + "&strtYymm=" + month + "&endYymm=" + month);
	}

	/**
	 * 월 누계(1~10일, 1~20일, 1~말일)를 전년 같은 구간과 비교. 구간 끝 다음 날 공개되므로 구간 끝+2일이 마감 전날 이하인 것만
	 */
	// ponytail: 공개일을 구간 끝+2일로 근사(실제는 다음 영업일 오전). 휴일이 끼면 늦게 잡힐 뿐 미래 자료는 섞이지 않는다
	static List<Map<String, Object>> tenDayExports(String body, List<String> names, Window w) {
		Map<String, Element> byPeriod = new TreeMap<>();
		for (Element e : Markup.elements(body, "item")) {
			YearMonth m = YearMonth.parse(Markup.tag(e, "priodMon"), DateTimeFormatter.ofPattern("yyyyMM"));
			String dt = Markup.tag(e, "priodDt");
			int endDay = Integer.parseInt(dt.substring(dt.indexOf('~') + 1));
			if (m.atDay(endDay).plusDays(2).toString().compareTo(w.to()) <= 0) {
				byPeriod.put(m + "|" + (endDay == m.lengthOfMonth() ? "말" : String.valueOf(endDay)) + "|" + m.atDay(endDay), e);
			}
		}
		if (byPeriod.isEmpty()) {
			return List.of();
		}
		String latest = ((TreeMap<String, Element>) byPeriod).lastKey();
		String[] k = latest.split("\\|");
		YearMonth m = YearMonth.parse(k[0]);
		String prefix = m.minusYears(1) + "|" + k[1] + "|";
		Element now = byPeriod.get(latest), before = byPeriod.entrySet().stream().filter(x -> x.getKey().startsWith(prefix)).map(Map.Entry::getValue)
				.findFirst().orElse(null);
		List<Map<String, Object>> out = new ArrayList<>();
		for (String name : names) {
			String field = String.format("itemUsdAmt%02d", TEN_DAY_ITEMS.indexOf(name) + 1);
			BigDecimal v = new BigDecimal(Markup.tag(now, field).replace(",", ""));
			String title = "관세청 " + name + " 수출 " + m + " 1~" + k[2].substring(8).replaceFirst("^0", "") + "일 " + eok(v.multiply(BigDecimal.valueOf(1000)));
			if (before != null) {
				title += " (전년 같은 기간 대비 " + pct(v, new BigDecimal(Markup.tag(before, field).replace(",", ""))) + ")";
			}
			out.add(OutlookItems.item("KR_CUSTOMS_EXPORT", title, null, k[2], PAGE));
		}
		return out;
	}

	/** 월 확정치는 다음 달 15일 무렵 공개된다. 그 날이 마감 전날 이하인 최신 달(yyyyMM) */
	// ponytail: 공개일을 다음 달 15일로 근사. 실제 공개가 늦으면 빈 응답이라 항목이 빠질 뿐이다
	static String hsMonth(Window w) {
		YearMonth m = YearMonth.parse(w.to().substring(0, 7));
		while (m.plusMonths(1).atDay(15).toString().compareTo(w.to()) > 0) {
			m = m.minusMonths(1);
		}
		return m.format(DateTimeFormatter.ofPattern("yyyyMM"));
	}

	/** 그 달 HS 세부 품목 수출액 합(총계 행 제외)을 전년 같은 달과 비교 */
	static List<Map<String, Object>> hsExport(String now, String lastYear, Sector.Hs hs, String month) {
		BigDecimal v = hsSum(now), before = hsSum(lastYear);
		if (v.signum() == 0) {
			return List.of();
		}
		YearMonth m = YearMonth.parse(month, DateTimeFormatter.ofPattern("yyyyMM"));
		String title = "관세청 " + hs.name() + "(HS " + hs.code() + ") 수출 " + m + " " + eok(v) + (before.signum() == 0 ? "" : " (전년 같은 달 대비 " + pct(v, before) + ")");
		return List.of(OutlookItems.item("KR_CUSTOMS_EXPORT", title, null, m.plusMonths(1).atDay(15).toString(), PAGE));
	}

	private static BigDecimal hsSum(String body) {
		return Markup.elements(body, "item").stream().filter(e -> !Markup.tag(e, "year").equals("총계")).map(e -> new BigDecimal(Markup.tag(e, "expDlr").isBlank() ? "0" : Markup.tag(e, "expDlr")))
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/** 달러 → "12.1억 달러" */
	private static String eok(BigDecimal dollars) {
		return dollars.divide(BigDecimal.valueOf(100_000_000), 1, RoundingMode.HALF_UP) + "억 달러";
	}

	private static String pct(BigDecimal now, BigDecimal before) {
		BigDecimal p = now.subtract(before).multiply(BigDecimal.valueOf(100)).divide(before, 1, RoundingMode.HALF_UP);
		return (p.signum() >= 0 ? "+" : "") + p + "%";
	}
}
