package com.buffetttest.data.dart;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 이름으로 찾는 상장사. 회사명 키({@link CompanyNames#keys}) → 종목 */
record ListedCompanies(Map<String, Listed> byKey) {

	/** listedShares: KRX 상장주식수. 있어야 현재 상장으로 본다 */
	record Listed(String stockCode, Long listedShares) {}

	/** lastTrade: KRX 시세가 있는 마지막 날(yyyyMMdd), 없으면 null */
	record Corp(String name, Listed listed, String lastTrade) {}

	/**
	 * 회사명 키 → 종목. 같은 키를 여러 회사가 가지면 바꾸지 않은 이름이 같은 회사, 그다음 최근까지 거래된 회사
	 * (상장폐지된 같은 이름 회사보다 지금 상장된 회사)
	 */
	static ListedCompanies of(List<Corp> corps) {
		List<Corp> recent = new ArrayList<>(corps);
		recent.sort(Comparator.comparing(Corp::lastTrade, Comparator.nullsLast(Comparator.reverseOrder())));
		Map<String, Listed> out = new HashMap<>();
		recent.forEach(c -> out.putIfAbsent(CompanyNames.keys(c.name()).iterator().next(), c.listed()));
		recent.forEach(c -> CompanyNames.keys(c.name()).forEach(k -> out.putIfAbsent(k, c.listed())));
		return new ListedCompanies(out);
	}

	/** 없으면 null */
	Listed find(String name) {
		return CompanyNames.keys(name).stream().map(byKey::get).filter(Objects::nonNull).findFirst().orElse(null);
	}
}
