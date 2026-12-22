package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.DartValues.num;
import static com.buffetttest.data.JsonDoc.obj;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.buffetttest.data.dart.Reports.Period;

/** 한 보고서의 전체 재무제표(fnlttSinglAcntAll) 행. field는 읽을 열(당기 thstrm_amount, 전기 frmtrm_amount 등). separate면 별도 재무 */
public record Statement(List<Map<String, String>> rows, boolean separate) {

	public static final Statement EMPTY = new Statement(List.of());

	public Statement(List<Map<String, String>> rows) {
		this(rows, false);
	}

	// 차입금·사채 계정(이름 규칙). 회사마다 유동·비유동·묶음 표기가 달라 이름 전체가 아니라 들어 있는 말로 찾는다
	private static final Pattern BORROWING = Pattern.compile("차입|(?<!공)사채|유동성장기(부채|채무|유동화채무)");
	private static final Pattern BORROWING_ADJUSTMENT = Pattern.compile("조정|할인|할증");
	private static final Set<String> PARENT_NAMES = Set.of("차입금", "차입부채", "사채");
	/** 차입금이 섞여 있을 수 있는 이름. 묶인 금액에서 차입금만 가르려면 주석이 필요해서, 이것만 있으면 무차입으로 보지 않는다 */
	private static final Pattern MAY_INCLUDE_BORROWING = Pattern.compile("(?<!비|파생)금융(상품)?부채|예수부채");

	/** 그 기간 재무제표. 연결이 없으면 별도로 대체하고, 기준일 뒤 정정본이면 비운다. 둘 다 issues에 남긴다 */
	public static Statement load(DartClient dart, String corp, String fs, Period period, String baseDate, List<Map<String, Object>> issues) {
		String label = "fnlttSinglAcntAll " + period;
		Statement got = orSeparate(div -> DartClient.rows(dart.get("fnlttSinglAcntAll", Map.of("corp_code", corp,
				"bsns_year", "" + period.year(), "reprt_code", period.reprtCode(), "fs_div", div), true)), fs, label, issues);
		return new Statement(Corrections.beforeDeadline(got.rows(), baseDate, label, issues), got.separate());
	}

	/**
	 * 연결(CFS) 기준인데 그 기간 OpenDART에 연결 재무가 없으면 별도(OFS)를 쓰고 SEPARATE_FALLBACK을 남긴다.
	 * 예: 2025년에는 종속회사가 없다가 2026년에 생긴 회사(알지노믹스·에코프로머티)
	 */
	static Statement orSeparate(Function<String, List<Map<String, String>>> fetch, String fs,
			String label, List<Map<String, Object>> issues) {
		List<Map<String, String>> rows = fetch.apply(fs);
		if (!rows.isEmpty() || !fs.equals("CFS")) {
			return new Statement(rows, !fs.equals("CFS"));
		}
		rows = fetch.apply("OFS");
		if (!rows.isEmpty()) {
			issues.add(obj("code", "SEPARATE_FALLBACK", "data", label, "rceptNo", rows.getFirst().get("rcept_no"),
					"message", "이 기간은 OpenDART에 연결 재무가 없어 별도 재무를 씀. 연결 기간과 섞여 비교가 어긋날 수 있음"));
		}
		return new Statement(rows, true);
	}

	public boolean isEmpty() {
		return rows.isEmpty();
	}

	/** 이 재무제표가 실린 보고서의 접수번호. 비었으면 null */
	public String rceptNo() {
		return rows.isEmpty() ? null : rows.getFirst().get("rcept_no");
	}

	/** 계정 ID(옛 접두어 ifrs_ 포함) 우선, 없으면 계정명. 값이 없으면 null */
	public Long pick(Account a, String field) {
		List<String> ids = new ArrayList<>();
		a.ids().forEach(i -> {
			ids.add(i);
			ids.add(i.replace("ifrs-full_", "ifrs_"));
		});
		for (var key : List.of(Map.entry("account_id", ids), Map.entry("account_nm", a.names()))) {
			for (String want : key.getValue()) {
				for (Map<String, String> r : rows) {
					Long v = num(r.get(field));
					if (a.sj().contains(r.get("sj_div")) && v != null
							&& r.getOrDefault(key.getKey(), "").replace(" ", "").equals(want.replace(" ", ""))
							&& !revenueTaggedAsProfit(a, r)) {
						return v;
					}
				}
			}
		}
		return null;
	}

	/** 매출 행에 영업이익 코드를 잘못 붙인 보고서가 있다(롯데렌탈 2022년) */
	private static boolean revenueTaggedAsProfit(Account a, Map<String, String> row) {
		return a == Account.OP && Account.REVENUE.names().contains(row.getOrDefault("account_nm", "").replace(" ", ""));
	}

	/**
	 * 설비투자(양수): 유형자산 취득 + 무형자산 취득 행 합(계약 v2 FCF의 "유형·무형 영업자산의 현금 취득액").
	 * 유형자산 취득이 없으면 null, 무형자산 취득 행이 없으면 0으로 본다
	 */
	public Long capex(String field) {
		Long ppe = pick(Account.CAPEX, field);
		if (ppe == null) {
			return null;
		}
		long sum = Math.abs(ppe);
		for (Map<String, String> r : rows) {
			Long v = num(r.get(field));
			String id = r.getOrDefault("account_id", "").replace("ifrs_", "ifrs-full_");
			if (Account.CF.contains(r.get("sj_div")) && v != null
					&& (Account.INTANGIBLE_CAPEX.ids().contains(id) || Account.INTANGIBLE_CAPEX.names().contains(r.getOrDefault("account_nm", "").replace(" ", "")))) {
				sum += Math.abs(v);
			}
		}
		return sum;
	}

	/**
	 * 차입금 행 합. 접두어 없는 이름(차입금·차입부채·사채)의 행이 바로 아래 이어지는 차입금 행들의 합과 같으면 상위 합계로 보고 뺀다
	 * (예: 미래에셋생명 차입부채 아래 사채). 단기·장기·유동성 행은 금액이 우연히 같을 수 있어 상위로 보지 않는다.
	 * 부채총계는 있는데 차입금이 들어 있을 만한 행이 하나도 없으면 무차입이라 0이고, 금융부채로만 묶여 있으면 값 없음(null)이다.
	 * ponytail: 금액 일치로 상하위를 추정. 하위 행 일부가 이름 규칙에 안 걸리는 회사는 여전히 이중 합산될 수 있다
	 */
	public Long borrowings(String field) {
		List<Long> vals = new ArrayList<>(); // 이어지는 차입금 행 묶음. 차입금이 아닌 행이 끼면 null로 끊는다
		List<Boolean> generic = new ArrayList<>();
		boolean unclear = false;
		for (Map<String, String> r : rows) {
			Long v = num(r.get(field));
			String nm = r.getOrDefault("account_nm", "").replace(" ", "");
			boolean balance = "BS".equals(r.get("sj_div")) && v != null;
			boolean named = balance && BORROWING.matcher(nm).find();
			unclear |= named || balance && MAY_INCLUDE_BORROWING.matcher(nm).find();
			vals.add(named && !BORROWING_ADJUSTMENT.matcher(nm).find() ? v : null);
			generic.add(PARENT_NAMES.contains(nm));
		}
		Long sum = null;
		for (int i = 0; i < vals.size(); i++) {
			Long v = vals.get(i);
			if (v == null) {
				continue;
			}
			long below = 0;
			boolean parent = false;
			for (int j = generic.get(i) ? i + 1 : vals.size(); j < vals.size() && vals.get(j) != null && !parent; j++) {
				below += vals.get(j);
				parent = v != 0 && below == v;
			}
			if (!parent) {
				sum = (sum == null ? 0 : sum) + v;
			}
		}
		return sum == null && !unclear && pick(Account.DEBT, field) != null ? Long.valueOf(0) : sum;
	}

	/** 현금흐름표 이자의 지급(영업·재무 분류 합, 절댓값) */
	public Long interestPaid(String field) {
		Long sum = null;
		for (Map<String, String> r : rows) {
			Long v = num(r.get(field));
			if ("CF".equals(r.get("sj_div")) && v != null && (r.getOrDefault("account_id", "").contains("InterestPaidClassifiedAs")
					|| r.getOrDefault("account_nm", "").replace(" ", "").matches("이자(의)?지급(\\(.*\\))?"))) {
				sum = (sum == null ? 0 : sum) + Math.abs(v);
			}
		}
		return sum;
	}
}
