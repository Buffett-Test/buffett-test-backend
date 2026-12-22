package com.buffetttest.data.dart;

import java.util.List;

/** 재무제표 계정을 찾는 규칙: 어느 재무제표(sj)에서 어떤 계정 ID, 없으면 어떤 계정명으로 */
public record Account(List<String> sj, List<String> ids, List<String> names) {

	static final List<String> IS = List.of("IS", "CIS"), BS = List.of("BS"), CF = List.of("CF");
	public static final Account REVENUE = new Account(IS, List.of("ifrs-full_Revenue"), List.of("매출액", "수익(매출액)", "영업수익", "매출"));
	public static final Account OP = new Account(IS, List.of("dart_OperatingIncomeLoss"), List.of("영업이익", "영업이익(손실)", "영업손실"));
	public static final Account NI = new Account(IS, List.of("ifrs-full_ProfitLoss"), List.of("당기순이익", "당기순이익(손실)", "분기순이익", "반기순이익"));
	public static final Account NI_OWN = new Account(IS, List.of("ifrs-full_ProfitLossAttributableToOwnersOfParent"), List.of());
	public static final Account TAX = new Account(IS, List.of("ifrs-full_IncomeTaxExpenseContinuingOperations"),
			List.of("법인세비용", "법인세비용(수익)", "법인세수익(비용)"));
	public static final Account PRETAX = new Account(IS, List.of("ifrs-full_ProfitLossBeforeTax"),
			List.of("법인세비용차감전순이익", "법인세비용차감전순이익(손실)"));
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
}
