package com.buffetttest.data.constituent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 시가총액 상위 근사 선정. 기존 편입 종목은 size + buffer 위 안에 있으면 남긴다(경계 종목이 매번 바뀌지 않게). */
final class Selection {

	record Stock(String code, String name, long marketCap) {}

	private Selection() {}

	/** KRX 일별매매정보 한 행이 지수 편입 대상인지. 지수 규칙의 근사: 보통주만, 스팩·리츠·관리·외국기업 제외 */
	static boolean eligible(Map<String, String> row) {
		String name = row.get("ISU_NM"), sect = row.getOrDefault("SECT_TP_NM", "");
		return row.get("ISU_CD").endsWith("0") && !row.get("ISU_CD").startsWith("9") // 외국기업 단축코드(900·950…)
				&& !row.getOrDefault("MKTCAP", "").isBlank()
				&& !name.contains("스팩") && !name.contains("리츠")
				&& !sect.contains("SPAC") && !sect.contains("관리") && !sect.contains("외국") && !sect.contains("투자주의");
	}

	// ponytail: 기준일 하루 시가총액만 본다. 실제 지수처럼 기간 평균이 필요하면 여러 날을 받아 평균
	static Set<String> select(List<Stock> stocks, Set<String> current, int size, int buffer) {
		List<String> ranked = stocks.stream()
				.sorted(Comparator.comparingLong(Stock::marketCap).reversed())
				.map(Stock::code)
				.toList();
		Set<String> picked = new LinkedHashSet<>();
		for (String code : ranked.subList(0, Math.min(size + buffer, ranked.size()))) {
			if (current.contains(code) && picked.size() < size) {
				picked.add(code);
			}
		}
		for (String code : ranked) {
			if (picked.size() >= size) {
				break;
			}
			picked.add(code);
		}
		return picked;
	}

	static List<String> diff(Set<String> a, Set<String> b) {
		List<String> out = new ArrayList<>(a);
		out.removeAll(b);
		return out;
	}
}
