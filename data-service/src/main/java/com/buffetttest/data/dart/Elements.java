package com.buffetttest.data.dart;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import com.buffetttest.data.dart.Reports.Period;


/**
 * OpenDART 구조화 응답 → 스냅샷 절(①③⑨⑫⑮). make_sample.py의 규칙을 옮겼다. 금액은 원 단위 정수, 비율은 소수.
 * 원문에서만 나오는 값(미상환 CB·BW 표, 내부회계 의견, 대주주 거래)은 null로 두고 A01-04에서 채운다.
 */
public final class Elements {

	private Elements() {}

	// ── 공통 ──────────────────────────────────────────────

	/** null 값을 허용하는 순서 있는 맵 */
	public static Map<String, Object> obj(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	public static Long num(String s) {
		if (s == null) {
			return null;
		}
		String t = s.replace(",", "").strip();
		return t.matches("-?\\d+") ? Long.valueOf(t) : null;
	}

	/** "8.51" → 0.0851. 숫자가 아니면 null */
	static BigDecimal pct(String s) {
		String t = s == null ? "" : s.replace(",", "").replace("%", "").strip();
		return t.matches("-?\\d+(\\.\\d+)?") ? new BigDecimal(t).movePointLeft(2).stripTrailingZeros() : null;
	}

	static String one(String s) {
		String t = s == null ? "" : s.replaceAll("\\s+", " ").strip();
		return t.isEmpty() || t.equals("-") ? null : t;
	}

	/**
	 * 응답 행 중 접수일이 기준일 뒤인 것(마감 후 정정본)이 있으면 그 응답을 쓰지 않는다.
	 * OpenDART는 정정 전 값을 주지 않으므로 응답 전체를 빼고 issues에 남긴다
	 */
	public static List<Map<String, String>> beforeDeadline(List<Map<String, String>> rows, String baseDate, String label,
			List<Map<String, Object>> issues) {
		String late = rows.stream().map(r -> r.getOrDefault("rcept_no", "")).filter(r -> r.length() >= 8 && r.substring(0, 8).compareTo(baseDate) > 0)
				.max(String::compareTo).orElse(null);
		if (late == null) {
			return rows;
		}
		issues.add(obj("code", "POST_DEADLINE_CORRECTION", "data", label, "rceptNo", late,
				"message", "기준일 뒤 정정본 값이라 이번 스냅샷에서 뺌. 다음 배치에 반영"));
		return List.of();
	}

	/**
	 * 연결(CFS) 기준인데 그 기간 OpenDART에 연결 재무가 없으면 별도(OFS)를 쓰고 SEPARATE_FALLBACK을 남긴다.
	 * 예: 2025년에는 종속회사가 없다가 2026년에 생긴 회사(알지노믹스·에코프로머티)
	 */
	public static List<Map<String, String>> statementsOrSeparate(java.util.function.Function<String, List<Map<String, String>>> fetch, String fs,
			String label, List<Map<String, Object>> issues) {
		List<Map<String, String>> rows = fetch.apply(fs);
		if (!rows.isEmpty() || !fs.equals("CFS")) {
			return rows;
		}
		rows = fetch.apply("OFS");
		if (!rows.isEmpty()) {
			issues.add(obj("code", "SEPARATE_FALLBACK", "data", label, "rceptNo", rows.getFirst().get("rcept_no"),
					"message", "이 기간은 OpenDART에 연결 재무가 없어 별도 재무를 씀. 연결 기간과 섞여 비교가 어긋날 수 있음"));
		}
		return rows;
	}

	public static Map<String, Object> head(String evidenceId, List<String> sourceIds, String presence) {
		return obj("evidenceId", evidenceId, "sourceIds", sourceIds, "presence", presence);
	}

	// ── ① 핵심 재무 ───────────────────────────────────────

	public record Account(List<String> sj, List<String> ids, List<String> names) {}

	private static final List<String> IS = List.of("IS", "CIS"), BS = List.of("BS"), CF = List.of("CF");
	public static final Account REVENUE = new Account(IS, List.of("ifrs-full_Revenue"), List.of("매출액", "수익(매출액)", "영업수익", "매출"));
	public static final Account OP = new Account(IS, List.of("dart_OperatingIncomeLoss"), List.of("영업이익", "영업이익(손실)", "영업손실"));
	public static final Account NI = new Account(IS, List.of("ifrs-full_ProfitLoss"), List.of("당기순이익", "당기순이익(손실)", "분기순이익", "반기순이익"));
	public static final Account NI_OWN = new Account(IS, List.of("ifrs-full_ProfitLossAttributableToOwnersOfParent"), List.of());
	static final Account ASSETS = new Account(BS, List.of("ifrs-full_Assets"), List.of("자산총계"));
	public static final Account DEBT = new Account(BS, List.of("ifrs-full_Liabilities"), List.of("부채총계"));
	public static final Account EQ = new Account(BS, List.of("ifrs-full_Equity"), List.of("자본총계"));
	public static final Account EQ_OWN = new Account(BS, List.of("ifrs-full_EquityAttributableToOwnersOfParent"), List.of());
	public static final Account CASH = new Account(BS, List.of("ifrs-full_CashAndCashEquivalents"), List.of("현금및현금성자산"));
	public static final Account CFO = new Account(CF, List.of("ifrs-full_CashFlowsFromUsedInOperatingActivities"),
			List.of("영업활동현금흐름", "영업활동으로 인한 현금흐름", "영업활동으로부터의 순현금유입"));
	static final Account CFI = new Account(CF, List.of("ifrs-full_CashFlowsFromUsedInInvestingActivities"),
			List.of("투자활동현금흐름", "투자활동으로 인한 현금흐름"));
	static final Account CFF = new Account(CF, List.of("ifrs-full_CashFlowsFromUsedInFinancingActivities"),
			List.of("재무활동현금흐름", "재무활동으로 인한 현금흐름"));
	static final Account CAPEX = new Account(CF, List.of("ifrs-full_PurchaseOfPropertyPlantAndEquipmentClassifiedAsInvestingActivities"),
			List.of("유형자산의 취득", "유형자산의취득"));
	/** 무형자산 취득. 여러 행(무형자산·개발 중·기타 무형자산)으로 나뉘어 각각 따로 나가므로 모두 더한다 */
	static final Account INTANGIBLE_CAPEX = new Account(CF, List.of("ifrs-full_PurchaseOfIntangibleAssetsClassifiedAsInvestingActivities",
			"dart_PurchaseOfIntangibleAssetsOtherThanGoodwill", "dart_PurchaseOfOtherIntangibleAssets", "dart_PurchaseOfIntangibleAssetsUnderDevelopment"),
			List.of("무형자산의취득", "무형자산취득", "무형자산의증가", "투자활동으로분류된무형자산의취득"));

	/**
	 * 설비투자(양수): 유형자산 취득 + 무형자산 취득 행 합(계약 v2 FCF의 "유형·무형 영업자산의 현금 취득액").
	 * 유형자산 취득이 없으면 null, 무형자산 취득 행이 없으면 0으로 본다
	 */
	public static Long capex(List<Map<String, String>> rows, String field) {
		Long ppe = pick(rows, CAPEX, field);
		if (ppe == null) {
			return null;
		}
		long sum = Math.abs(ppe);
		for (Map<String, String> r : rows) {
			Long v = num(r.get(field));
			String id = r.getOrDefault("account_id", "").replace("ifrs_", "ifrs-full_");
			if (CF.contains(r.get("sj_div")) && v != null
					&& (INTANGIBLE_CAPEX.ids().contains(id) || INTANGIBLE_CAPEX.names().contains(r.getOrDefault("account_nm", "").replace(" ", "")))) {
				sum += Math.abs(v);
			}
		}
		return sum;
	}

	/** 계정 ID(옛 접두어 ifrs_ 포함) 우선, 없으면 계정명. 값이 없으면 null */
	public static Long pick(List<Map<String, String>> rows, Account a, String field) {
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
							&& r.getOrDefault(key.getKey(), "").replace(" ", "").equals(want.replace(" ", ""))) {
						return v;
					}
				}
			}
		}
		return null;
	}

	// 차입금·사채 계정 합(이름 규칙)
	private static final Pattern BORROWING = Pattern.compile(
			"(단기|장기|유동성장기)?차입(금|부채)|(유동성)?사채|유동성장기부채|전환사채|교환사채|신주인수권부사채");
	private static final Set<String> PARENT_NAMES = Set.of("차입금", "차입부채", "사채");

	/**
	 * 차입금 행 합. 접두어 없는 이름(차입금·차입부채·사채)의 행이 바로 아래 이어지는 차입금 행들의 합과 같으면 상위 합계로 보고 뺀다
	 * (예: 미래에셋생명 차입부채 아래 사채). 단기·장기·유동성 행은 금액이 우연히 같을 수 있어 상위로 보지 않는다.
	 * ponytail: 금액 일치로 상하위를 추정. 하위 행 일부가 이름 규칙에 안 걸리는 회사는 여전히 이중 합산될 수 있다
	 */
	public static Long borrowings(List<Map<String, String>> rows, String field) {
		List<Long> vals = new ArrayList<>(); // 이어지는 차입금 행 묶음. 차입금이 아닌 행이 끼면 null로 끊는다
		List<Boolean> generic = new ArrayList<>();
		for (Map<String, String> r : rows) {
			Long v = num(r.get(field));
			String nm = r.getOrDefault("account_nm", "").replace(" ", "");
			vals.add("BS".equals(r.get("sj_div")) && v != null && BORROWING.matcher(nm).matches() ? v : null);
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
		return sum;
	}

	/** 한 기간 행. is·bs·cf는 각 재무제표 묶음에서 읽을 필드 이름(없으면 그 묶음은 null) */
	private static Map<String, Object> row(String period, String type, List<Map<String, String>> st, String is, String bs, String cf) {
		Function<Account, Long> f = a -> {
			String field = a.sj() == BS ? bs : a.sj() == CF ? cf : is;
			return field == null ? null : pick(st, a, field);
		};
		Long capex = cf == null ? null : capex(st, cf);
		return obj("period", period, "periodType", type,
				"revenue", f.apply(REVENUE), "operatingIncome", f.apply(OP),
				"netIncome", f.apply(NI), "netIncomeControlling", f.apply(NI_OWN),
				"totalAssets", f.apply(ASSETS), "totalLiabilities", f.apply(DEBT),
				"totalEquity", f.apply(EQ), "equityControlling", f.apply(EQ_OWN),
				"cfo", f.apply(CFO), "cfi", f.apply(CFI), "cff", f.apply(CFF),
				"capex", capex,
				"cash", f.apply(CASH), "borrowings", bs == null ? null : borrowings(st, bs));
	}

	/**
	 * 기간별 행. 사업보고서가 최신이면 최근 3개 사업연도. 분기·반기가 최신이면 올해 누계, 최근 분기 단독, 전년 동기 누계, 최근 2개 사업연도.
	 * 분기 보고서의 손익 thstrm_amount는 석 달, thstrm_add_amount는 누계. 현금흐름 thstrm_amount는 누계라 단독 값은 직전 분기 누계를 뺀다.
	 */
	static List<Map<String, Object>> coreRows(Period latest, List<Map<String, String>> q, List<Map<String, String>> annual,
			List<Map<String, String>> prevQuarter) {
		int y = latest.year();
		List<Map<String, Object>> rows = new ArrayList<>();
		if (latest.month() == 12) {
			rows.add(row("FY" + y, "FY", annual, "thstrm_amount", "thstrm_amount", "thstrm_amount"));
			rows.add(row("FY" + (y - 1), "FY", annual, "frmtrm_amount", "frmtrm_amount", "frmtrm_amount"));
			rows.add(row("FY" + (y - 2), "FY", annual, "bfefrmtrm_amount", "bfefrmtrm_amount", "bfefrmtrm_amount"));
			return rows;
		}
		String quarter = "Q" + latest.month() / 3;
		// 1분기는 누계가 곧 단독. 일부 회사는 1분기 누계 필드를 비워 둔다
		String cumIs = latest.month() == 3 ? "thstrm_amount" : "thstrm_add_amount";
		rows.add(row(y + quarter, "CUMULATIVE", q, cumIs, "thstrm_amount", "thstrm_amount"));
		if (latest.month() > 3) {
			Map<String, Object> single = row(y + quarter, "QUARTER", q, "thstrm_amount", null, null);
			for (var e : Map.of("cfo", CFO, "cfi", CFI, "cff", CFF).entrySet()) {
				Long cum = pick(q, e.getValue(), "thstrm_amount"), before = pick(prevQuarter, e.getValue(), "thstrm_amount");
				single.put(e.getKey(), cum == null || before == null ? null : cum - before);
			}
			Long cum = capex(q, "thstrm_amount"), before = capex(prevQuarter, "thstrm_amount");
			single.put("capex", cum == null || before == null ? null : cum - before);
			rows.add(single);
		}
		rows.add(row((y - 1) + quarter, "CUMULATIVE", q, "frmtrm_add_amount", null, "frmtrm_amount"));
		rows.add(row("FY" + (y - 1), "FY", annual, "thstrm_amount", "thstrm_amount", "thstrm_amount"));
		rows.add(row("FY" + (y - 2), "FY", annual, "frmtrm_amount", "frmtrm_amount", "frmtrm_amount"));
		return rows;
	}

	// ── ③ 주주환원·자금조달 ────────────────────────────────

	/** alotMatter: 보통주 주당 현금배당금(원), 현금배당금총액(백만원 → 원), 배당성향·수익률(% → 소수) */
	static List<Map<String, Object>> dividends(Period latest, List<Map<String, String>> rows) {
		String now = latest.month() == 12 ? "" + latest.year() : latest.year() + "Q" + latest.month() / 3;
		String[][] cols = {{"thstrm", now}, {"frmtrm", "" + (latest.year() - 1)}, {"lwfr", "" + (latest.year() - 2)}};
		List<Map<String, Object>> out = new ArrayList<>();
		for (String[] c : cols) {
			Long perShare = null, total = null;
			BigDecimal payout = null, yield = null;
			for (Map<String, String> r : rows) {
				String se = r.getOrDefault("se", "").replace(" ", ""), v = r.get(c[0]);
				boolean common = !"우선주".equals(r.get("stock_knd"));
				if (se.startsWith("주당현금배당금") && common && perShare == null) {
					perShare = num(v);
				} else if (se.startsWith("현금배당금총액")) {
					Long m = num(v);
					total = m == null ? null : m * (se.contains("백만원") ? 1_000_000 : 1);
				} else if (se.contains("현금배당성향") && payout == null) {
					payout = pct(v);
				} else if (se.startsWith("현금배당수익률") && common && yield == null) {
					yield = pct(v);
				}
			}
			out.add(obj("period", c[1], "periodType", c[0].equals("thstrm") && latest.month() != 12 ? "CUMULATIVE" : "FY",
					"perShare", perShare, "total", total, "payoutRatio", payout, "yield", yield));
		}
		return out;
	}

	/** irdsSttus: since(YYYYMMDD) 이후 증자·감자 */
	static List<Map<String, Object>> capitalChanges(List<Map<String, String>> rows, String since) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map<String, String> r : rows) {
			String day = r.getOrDefault("isu_dcrs_de", "").replaceAll("\\D", "");
			if (day.length() == 8 && day.compareTo(since) >= 0) {
				out.add(obj("date", day.substring(0, 4) + "-" + day.substring(4, 6) + "-" + day.substring(6),
						"type", one(r.get("isu_dcrs_stle")), "stockKind", one(r.get("isu_dcrs_stock_knd")),
						"shares", num(r.get("isu_dcrs_qy")), "faceValue", num(r.get("isu_dcrs_mstvdv_fval_amount")),
						"pricePerShare", num(r.get("isu_dcrs_mstvdv_amount"))));
			}
		}
		out.sort(Comparator.comparing((Map<String, Object> m) -> (String) m.get("date")).reversed());
		return out;
	}

	/** cprndNrdmpBlce 합계 행의 회사채 미상환 잔액(원). 응답이 없으면 null, "-"면 0 */
	static Long bondsOutstanding(List<Map<String, String>> rows) {
		return rows.stream().filter(r -> "합계".equals(one(r.get("remndr_exprtn2")))).findFirst()
				.map(r -> {
					Long v = num(r.get("sm"));
					return v == null ? 0L : v;
				}).orElse(null);
	}

	// ── ⑨ 감사의견 ───────────────────────────────────────

	private static final Pattern GOING_CONCERN = Pattern.compile("계속기업.*(불확실|의문)");

	/** 사업보고서의 당기 감사의견. 계속기업 불확실성은 최신·사업보고서의 강조사항·특기사항 문구로 판정 */
	static Map<String, Object> audit(List<Map<String, String>> annual, List<Map<String, String>> latest) {
		Map<String, String> cur = annual.stream().filter(r -> r.getOrDefault("bsns_year", "").contains("당기")).findFirst()
				.orElse(annual.isEmpty() ? null : annual.get(0));
		if (cur == null) {
			return null;
		}
		String emphasis = none(cur.get("emphs_matter"));
		List<String> kam = new ArrayList<>();
		String k = none(cur.get("core_adt_matter"));
		if (k != null) {
			for (String line : cur.get("core_adt_matter").split("\\n")) {
				String t = one(line.replaceFirst("^\\s*\\d+[.)]\\s*", ""));
				if (t != null) {
					kam.add(t);
				}
			}
		}
		boolean concern = false;
		for (Map<String, String> r : concat(annual, latest)) {
			concern |= GOING_CONCERN.matcher(r.getOrDefault("emphs_matter", "") + " " + r.getOrDefault("adt_reprt_spcmnt_matter", "")).find();
		}
		String opinion = one(cur.get("adt_opinion"));
		return obj("opinion", opinion == null ? null : opinion.replaceFirst("의견$", ""), "auditor", one(cur.get("adtor")),
				"emphasis", emphasis, "keyAuditMatters", kam, "goingConcern", concern, "internalControlOpinion", null);
	}

	private static String none(String s) {
		String t = one(s);
		return t == null || t.matches("해당\\s*사항\\s*없음|없음|해당없음") ? null : t;
	}

	private static <T> List<T> concat(List<T> a, List<T> b) {
		List<T> out = new ArrayList<>(a);
		out.addAll(b);
		return out;
	}

	// ── ⑫ 지배구조 신호 ───────────────────────────────────

	/** status 000이어도 key 값이 모두 "-"인 표(분기보고서에서 기재를 생략한 경우). 결정 기록 16절: 이때는 직전 보고서 값을 쓴다 */
	static boolean blank(List<Map<String, String>> rows, String key) {
		return rows.stream().allMatch(r -> one(r.get(key)) == null);
	}

	/** hyslrSttus: 보통주(의결권 있는 주식) 기준 최대주주 본인과 특수관계인 합계(계) */
	static Map<String, Object> largestHolder(List<Map<String, String>> rows) {
		Map<String, String> self = null, total = null;
		for (Map<String, String> r : rows) {
			String kind = one(r.get("stock_knd"));
			// "보통주", "의결권 있는 주식"(SK하이닉스), "의결권 있는 보통주". "의결권 없는 …"·우선주는 제외
			if (kind == null || !(kind.equals("보통주") || kind.startsWith("의결권 있는"))) {
				continue;
			}
			String nm = one(r.get("nm")), relate = r.getOrDefault("relate", "");
			if ("계".equals(nm)) {
				total = r;
			} else if (self == null && relate.matches(".*(최대주주\\s*본인|^본인|本人|^최대주주$).*")) {
				self = r;
			}
		}
		if (self == null) {
			return null;
		}
		return obj("name", one(self.get("nm")), "ratio", pct(self.get("trmend_posesn_stock_qota_rt")),
				"ratioWithRelated", total == null ? null : pct(total.get("trmend_posesn_stock_qota_rt")));
	}

	/** hyslrChgSttus: since(YYYYMMDD) 이후 최대주주 변동 */
	static List<Map<String, Object>> holderChanges(List<Map<String, String>> rows, String since) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map<String, String> r : rows) {
			String day = r.getOrDefault("change_on", "").replaceAll("\\D", "");
			if (day.length() == 8 && day.compareTo(since) >= 0) {
				out.add(obj("date", day.substring(0, 4) + "-" + day.substring(4, 6) + "-" + day.substring(6),
						"holder", one(r.get("mxmm_shrholdr_nm")), "ratio", pct(r.get("qota_rt")), "cause", one(r.get("change_cause"))));
			}
		}
		return out;
	}

	// ── ⑮ 상장 보유지분 ───────────────────────────────────

	/** 회사명 비교용: 괄호 표기·㈜·주식회사·공백 제거, 소문자 */
	/**
	 * 회사명 비교 키들. 주석 표시((*1,4)), 주식 종류(보통주), 법인 표기를 지우고, 한글로 적은 영문 약자(엘지·에스케이·씨제이)를
	 * 영문으로 바꾼다. 약자가 어디서 끝나는지 모르므로(엘지유플러스 = LG유플러스, 씨제이이엔엠 = CJ ENM) 끊는 위치마다 키를 만든다.
	 * DART 회사명과 타법인출자현황의 투자처 이름에 똑같이 쓰고, 키가 하나라도 겹치면 같은 회사
	 */
	static java.util.Set<String> keys(String name) {
		String s = name.replaceAll("\\(\\*[\\d,]*\\)|\\(주\\d*\\)|\\*\\d*\\)?|\\([^()]*상장\\)|\\(?보통주\\)?|㈜|주식회사|\\s", "");
		java.util.Set<String> out = new java.util.LinkedHashSet<>();
		out.add(s); // 첫 키는 바꾸지 않은 이름(디지아이가 DGI보다 디지아이에 먼저 맞도록)
		latin(s, 0, "", out);
		return out.stream().map(String::toLowerCase).collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
	}

	/** 긴 이름부터. 앤은 &(케이티앤지 = KT&G) */
	private static final String[][] LETTERS = {{"더블유", "w"}, {"에이치", "h"}, {"에이", "a"}, {"에프", "f"}, {"에스", "s"},
			{"엑스", "x"}, {"브이", "v"}, {"아이", "i"}, {"제이", "j"}, {"케이", "k"}, {"제트", "z"}, {"와이", "y"}, {"비", "b"},
			{"씨", "c"}, {"디", "d"}, {"이", "e"}, {"지", "g"}, {"엘", "l"}, {"엠", "m"}, {"엔", "n"}, {"오", "o"}, {"피", "p"},
			{"큐", "q"}, {"알", "r"}, {"티", "t"}, {"유", "u"}, {"앤", "&"}};

	/** 영문 글자 이름이 두 개 이상 이어진 곳만 영문으로(이마트·에스원처럼 하나뿐이면 그대로). 이어진 곳마다 2개 이상 어디서 끊어도 키 */
	private static void latin(String s, int from, String done, java.util.Set<String> out) {
		if (out.size() > 64) { // ponytail: 이름 하나에 이어진 곳이 여럿이면 경우가 늘어 상한. 실제 회사명은 한두 곳
			return;
		}
		for (int i = from; i < s.length(); i++) {
			List<Integer> ends = new ArrayList<>();
			List<String> runs = new ArrayList<>();
			StringBuilder run = new StringBuilder();
			int j = i;
			next:
			while (j < s.length()) {
				for (String[] l : LETTERS) {
					if (s.startsWith(l[0], j)) {
						run.append(l[1]);
						j += l[0].length();
						ends.add(j);
						runs.add(run.toString());
						continue next;
					}
				}
				break;
			}
			if (ends.size() >= 2) {
				String before = done + s.substring(from, i);
				for (int k = 1; k < ends.size(); k++) {
					latin(s, ends.get(k), before + runs.get(k), out);
				}
				out.add(before + s.substring(i)); // 바꾸지 않은 경우(한글 이름)
				return;
			}
		}
		out.add(done + s.substring(from));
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

	record Listed(String stockCode, Long listedShares) {}

	/**
	 * otrCprInvstmntSttus 중 상장사(listed: 정규화한 회사명 → 종목, KRX 상장주식수가 있어야 현재 상장으로 본다). 장부가 큰 순 10곳과 경영참여 목적은 모두.
	 * 시가(marketValue)는 시세 수집(A02) 뒤 스냅샷에서 계산한다
	 */
	/** lastTrade: KRX 시세가 있는 마지막 날(yyyyMMdd), 없으면 null */
	record Corp(String name, Listed listed, String lastTrade) {}

	/**
	 * 회사명 키 → 종목. 같은 키를 여러 회사가 가지면 바꾸지 않은 이름이 같은 회사, 그다음 최근까지 거래된 회사
	 * (상장폐지된 같은 이름 회사보다 지금 상장된 회사)
	 */
	static Map<String, Listed> index(List<Corp> corps) {
		List<Corp> recent = new ArrayList<>(corps);
		recent.sort(java.util.Comparator.comparing(Corp::lastTrade, java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())));
		Map<String, Listed> out = new java.util.HashMap<>();
		recent.forEach(c -> out.putIfAbsent(keys(c.name()).iterator().next(), c.listed()));
		recent.forEach(c -> keys(c.name()).forEach(k -> out.putIfAbsent(k, c.listed())));
		return out;
	}

	static Listed find(Function<String, Listed> listed, String name) {
		return keys(name).stream().map(listed).filter(java.util.Objects::nonNull).findFirst().orElse(null);
	}

	static List<Map<String, Object>> listedHoldings(List<Map<String, String>> rows, Function<String, Listed> listed) {
		List<Map<String, String>> stakes = new ArrayList<>(rows.stream()
				.filter(r -> {
					Listed l = r.get("inv_prm") == null ? null : find(listed, r.get("inv_prm"));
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
			Listed l = find(listed, r.get("inv_prm"));
			BigDecimal ownership = pct(r.get("trmend_blce_qota_rt"));
			out.add(obj("name", one(r.get("inv_prm")), "stockCode", l.stockCode(),
					"shares", shares(num(r.get("trmend_blce_qy")), ownership, l.listedShares()),
					"sharesReported", num(r.get("trmend_blce_qy")), "ownership", ownership,
					"purpose", one(r.get("invstmnt_purps")), "bookValue", num(r.get("trmend_blce_acntbk_amount")),
					"marketValue", null));
		}
		return out;
	}
}
