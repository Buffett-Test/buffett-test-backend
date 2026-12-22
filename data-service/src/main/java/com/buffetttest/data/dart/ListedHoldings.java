package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.DartValues.num;
import static com.buffetttest.data.dart.DartValues.one;
import static com.buffetttest.data.dart.DartValues.pct;
import static com.buffetttest.data.JsonDoc.obj;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** ⑮ 상장 보유지분 */
final class ListedHoldings {

	private ListedHoldings() {}

	/**
	 * otrCprInvstmntSttus 중 상장사. 장부가 큰 순 10곳과 경영참여 목적은 모두.
	 * 시가(marketValue)는 스냅샷을 만들 때 HoldingsValuation이 채운다
	 */
	static List<Map<String, Object>> items(List<Map<String, String>> rows, ListedCompanies listed) {
		List<Map<String, String>> stakes = new ArrayList<>(rows.stream()
				.filter(r -> {
					ListedCompanies.Listed l = r.get("inv_prm") == null ? null : listed.find(r.get("inv_prm"));
					return l != null && l.listedShares() != null; // 고유번호에 종목코드가 남은 비상장·상장폐지 회사 제외
				}).toList());
		stakes.sort(Comparator.comparing((Map<String, String> r) -> {
			Long v = num(r.get("trmend_blce_acntbk_amount"));
			return v == null ? 0 : v;
		}).reversed());
		List<Map<String, Object>> out = new ArrayList<>();
		for (int i = 0; i < stakes.size(); i++) {
			Map<String, String> r = stakes.get(i);
			if (i >= 10 && !r.getOrDefault("invstmnt_purps", "").contains("경영")) {
				continue;
			}
			ListedCompanies.Listed l = listed.find(r.get("inv_prm"));
			BigDecimal ownership = pct(r.get("trmend_blce_qota_rt"));
			out.add(obj("name", one(r.get("inv_prm")), "stockCode", l.stockCode(),
					"shares", shares(num(r.get("trmend_blce_qy")), ownership, l.listedShares()),
					"sharesReported", num(r.get("trmend_blce_qy")), "ownership", ownership,
					"purpose", one(r.get("invstmnt_purps")), "bookValue", num(r.get("trmend_blce_acntbk_amount")),
					"marketValue", null));
		}
		return out;
	}

	/**
	 * 수량 단위 검산: 보유 수량 ÷ 상장주식수가 공시 지분율과 맞으면 주, 1000배가 맞으면 천 주(HLB 등).
	 * 둘 다 맞지 않으면(우선주 포함 지분율, 기준일 차이 등) null
	 */
	static Long shares(Long reported, BigDecimal ownership, Long listedShares) {
		if (reported == null || ownership == null || listedShares == null || listedShares == 0 || ownership.signum() == 0) {
			return null;
		}
		for (long unit : new long[] {1, 1000}) {
			double ratio = (double) reported * unit / listedShares;
			if (Math.abs(ratio / ownership.doubleValue() - 1) < 0.1 || Math.abs(ratio - ownership.doubleValue()) < 0.002) {
				return reported * unit;
			}
		}
		return null;
	}
}
