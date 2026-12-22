package com.buffetttest.data.valuation;

import static com.buffetttest.data.JsonDoc.obj;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

import org.springframework.stereotype.Component;

import com.buffetttest.data.dart.ListedHoldingsService;
import com.buffetttest.data.krx.Krx;
import com.buffetttest.data.krx.PriceHistory;

/**
 * ⑮ 상장 보유지분의 시가(재무지표 입력 계약 9절): 검증한 수량 × 기준일 종가.
 * 목록에 있는 상장사만 더한 값이라 순자산가치가 아니고, 비상장 지분은 추정하지 않는다.
 * KRX 시세에서 나온 값이라 공개 영역에는 넣지 않는다
 */
@Component
public class HoldingsValuation {

	private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;
	private static final String PATH = "/sections/listedHoldings";

	private final Krx krx;

	HoldingsValuation(Krx krx) {
		this.krx = krx;
	}

	/** 기업 유형 판정용(결정 기록 26절): 보유지분 시가 합계 ÷ 시가총액. 보유 목록이 없거나 시가를 하나도 구하지 못하면 null */
	Double toMarketCap(ListedHoldingsService.Holdings holdings, String priceDate, Long marketCap) {
		if (holdings == null) {
			return null;
		}
		Object ratio = value(holdings.items(), holdings.sharesAsOf(), priceDate, marketCap, prices(holdings.sharesAsOf(), priceDate))
				.get("marketValueToMarketCap");
		return ratio == null ? null : ((Number) ratio).doubleValue();
	}

	/** 스냅샷에 합칠 ⑮ 절: /v1/elements의 절에 시가를 채운 것. 보유지분이 없으면 null(원래 절을 그대로 쓴다) */
	public Map<String, Object> part(Map<String, Object> elements, Map<String, Object> valuation) {
		return part(elements, valuation, this::prices);
	}

	/** prices: (수량 기준일, 종가 날짜) → 종목코드 → 일별 시세 */
	@SuppressWarnings("unchecked")
	static Map<String, Object> part(Map<String, Object> elements, Map<String, Object> valuation,
			BiFunction<String, String, Function<String, List<PriceHistory.Day>>> prices) {
		Map<String, Object> section = (Map<String, Object>) ((Map<String, Object>) elements.get("sections")).get("listedHoldings");
		if (!"PRESENT".equals(section.get("presence"))) {
			return null;
		}
		String dartId = ((List<String>) section.get("sourceIds")).getFirst(), krxId = "KRX"; // 스냅샷에서 번호를 다시 매긴다
		Map<String, Object> report = ((List<Map<String, Object>>) elements.get("sources")).stream()
				.filter(s -> dartId.equals(s.get("sourceId"))).findFirst().orElseThrow();
		String sharesAsOf = (String) report.get("periodEnd"), priceDate = (String) valuation.get("priceDate");
		Long marketCap = (Long) ((Map<String, Object>) ((Map<String, Object>) valuation.get("sections")).get("valuation")).get("marketCap");

		List<String> both = List.of(dartId, krxId);
		Map<String, Object> filled = new LinkedHashMap<>(section);
		filled.put("sourceIds", both);
		filled.putAll(value((List<Map<String, Object>>) section.get("items"), sharesAsOf, priceDate, marketCap, prices.apply(sharesAsOf, priceDate)));

		Map<String, Object> fieldSources = new LinkedHashMap<>();
		List<Map<String, Object>> items = (List<Map<String, Object>>) filled.get("items");
		for (int i = 0; i < items.size(); i++) {
			fieldSources.put(PATH + "/items/" + i + (items.get(i).containsKey("reasonCode") ? "/reasonCode" : "/marketValue"), both);
		}
		for (String f : List.of("marketValueTotal", "marketValueToMarketCap", "valuedCount", "missingCount")) {
			fieldSources.put(PATH + "/" + f, both);
		}
		fieldSources.put(PATH + "/priceDate", List.of(krxId));

		String day = LocalDate.parse(priceDate).format(YMD);
		Map<String, Object> krxSource = obj("sourceId", krxId, "kind", "KRX_PRICE", "versionId", "krx-daily-" + day, "observationDate", priceDate,
				"availability", obj("availableBy", ValuationService.priceAvailableBy(LocalDate.parse(priceDate)), "method", "SOURCE_RECORD",
						"recordRef", "records/krx/" + day));
		return obj("sources", List.of(report, krxSource), "fieldSources", fieldSources, "sections", obj("listedHoldings", filled));
	}

	/** sharesAsOf(수량 기준일)부터 priceDate까지의 시세. 받지 않은 날이 있으면 분할 여부를 알 수 없어 빈 목록 */
	private Function<String, List<PriceHistory.Day>> prices(String sharesAsOf, String priceDate) {
		// 기준일이 휴장이면 그 직전 거래일 종가와 비교해야 해서 열흘 앞부터 본다
		LocalDate from = LocalDate.parse(sharesAsOf).minusDays(10), to = LocalDate.parse(priceDate);
		boolean complete = krx.missingDays(from, to) == 0;
		return code -> complete ? krx.history(code, from, to.format(YMD)) : List.of();
	}

	/** 항목마다 시가를 채우고 합계·비율·건수를 붙인다. 일부가 빠지면 합계는 구한 것만 더한 값이다 */
	static Map<String, Object> value(List<Map<String, Object>> items, String sharesAsOf, String priceDate, Long marketCap,
			Function<String, List<PriceHistory.Day>> prices) {
		String sharesDay = LocalDate.parse(sharesAsOf).format(YMD), priceDay = LocalDate.parse(priceDate).format(YMD);
		List<Map<String, Object>> out = new ArrayList<>();
		long total = 0;
		int valued = 0;
		for (Map<String, Object> item : items) {
			Map<String, Object> copy = new LinkedHashMap<>(item);
			out.add(copy);
			Long shares = (Long) item.get("shares");
			List<PriceHistory.Day> days = shares == null ? List.of() : prices.apply((String) item.get("stockCode"));
			String missing = shares == null ? "SHARES_UNVERIFIED"
					: days.isEmpty() || !days.getLast().date().equals(priceDay) ? "PRICE_MISSING"
					: PriceHistory.sharesChangedAfter(days, sharesDay) ? "SHARE_COUNT_CHANGED" : null;
			if (missing != null) {
				copy.put("reasonCode", missing);
				continue;
			}
			long value = shares * days.getLast().close();
			copy.put("marketValue", value);
			total += value;
			valued++;
		}
		return obj("items", out, "marketValueTotal", valued == 0 ? null : total,
				"marketValueToMarketCap", valued == 0 || marketCap == null || marketCap == 0 ? null : PriceHistory.ratio((double) total / marketCap),
				"valuedCount", valued, "missingCount", items.size() - valued, "sharesAsOf", sharesAsOf, "priceDate", priceDate);
	}
}
