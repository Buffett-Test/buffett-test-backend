package com.buffetttest.evaluation.screening;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import com.buffetttest.evaluation.screening.ScreeningInput.Company;


/**
 * Quantitative pre-screening (decision record §12, §15, §16, §20 and the B02 user decisions in
 * evaluation-service/README.md). Pure function of the screening response and last week's candidates.
 *
 * <p>Thresholds marked "provisional" are not fixed by the decision record. They start here and are
 * adjusted after the first 350-company run (§12: "실제 350개 결과를 보고 조정").
 */
final class WeeklyScreening {

	/**
	 * Stored with every weekly plan. Raise it whenever a change here, in CompanyType or in Company could select
	 * differently, and add what changed to README "선별 규칙 버전".
	 */
	static final String RULE_VERSION = "4";
	/** {@link #rank}: equal scores by companyId ascending. */
	static final String TIE_BREAK = "COMPANY_ID_ASC";
	static final int TARGET = 30;
	/** §12 "업종당 상한(관점당 3개)": at most 3 per DART division in each perspective. */
	static final int PER_INDUSTRY = 3;
	static final int MIN_INDUSTRY_GROUP = 8;

	// provisional guard thresholds
	static final int DECLINED_QUARTERS_GUARD = 3;
	static final int DECLINED_QUARTERS_GUARD_CYCLICAL = 2;
	// The debt-ratio surge thresholds are with the check, in ScreeningInput.Company.
	static final double ONE_OFF_INCOME_RATIO = 1.5;

	enum Perspective { VALUE, QUALITY, IMPROVEMENT }

	/** Companies a percentile was taken among. */
	record PeerGroup(String name, int size) {}

	/**
	 * industry: DART division for the cap. peerGroups and components are what the score was made of; they are kept
	 * for the record only and never read again by the selection.
	 */
	record Ranked(String companyId, double score, Map<String, PeerGroup> peerGroups, Map<String, Double> components,
			String industry, List<String> flags) {

		/** VALUE ranking peer group (null elsewhere). */
		String industryGroup() {
			PeerGroup group = peerGroups.get("industry");
			return group == null ? null : group.name();
		}
	}

	record Selection(String companyId, String selectedBy, Integer rank, Map<Perspective, Integer> ranks,
			List<String> flags) {}

	/** industryCapSkipped: per perspective and industry, the companies passed over in ranking order. */
	record Result(ScreeningInput input, List<String> previousCandidates, List<Selection> selected,
			Map<String, String> previousExcluded,
			Map<String, List<String>> commonExclusions, Map<Perspective, List<Ranked>> rankings,
			Map<Perspective, Map<String, List<String>>> perspectiveExclusions,
			Map<Perspective, Map<String, List<String>>> industryCapSkipped) {

		List<String> companyIds() {
			return selected.stream().map(Selection::companyId).toList();
		}

		Map<Perspective, Map<String, Integer>> industryCapSkips() {
			Map<Perspective, Map<String, Integer>> out = new EnumMap<>(Perspective.class);
			industryCapSkipped.forEach((p, skipped) -> {
				Map<String, Integer> counts = new HashMap<>();
				skipped.forEach((industry, companyIds) -> counts.put(industry, companyIds.size()));
				out.put(p, counts);
			});
			return out;
		}

		int shortfall() {
			return TARGET - selected.size();
		}

		/** Eligible companies left out only because their industry reached the cap in every perspective. */
		long cappedOut() {
			var chosen = new HashSet<>(companyIds());
			return rankings.values().stream().flatMap(List::stream).map(Ranked::companyId)
					.filter(id -> !chosen.contains(id)).distinct().count();
		}

		String shortfallReason() {
			String reason = "Only " + selected.size() + " companies passed the common exclusions and at least one perspective";
			long capped = cappedOut();
			return capped == 0 ? reason : reason + " within the per-industry cap; " + capped
					+ " more are eligible but their industry already has " + PER_INDUSTRY + " in each perspective they qualify for";
		}

		/**
		 * Stored with the weekly plan so selection, exclusions and shortfall stay auditable, and so the selection can
		 * be restored from the record alone (B09-04). For administrators only: scores and ranks never go to the
		 * models, the report or the channel.
		 */
		Map<String, Object> record() {
			Map<String, Object> out = new LinkedHashMap<>();
			out.put("priceDate", input.priceDate().toString());
			out.put("asOf", input.asOf().toString());
			out.put("ruleVersion", RULE_VERSION);
			out.put("tieBreak", TIE_BREAK);
			out.put("target", TARGET);
			Map<String, String> names = new LinkedHashMap<>();
			input.companies().forEach(c -> names.put(c.companyId(), c.name()));
			out.put("selected", selected.stream().map(s -> {
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("companyId", s.companyId());
				// Shown in the private report (B03-03); the screening response is the only place names come from.
				row.put("name", names.get(s.companyId()));
				row.put("selectedBy", s.selectedBy());
				row.put("rank", s.rank());
				row.put("ranks", s.ranks());
				row.put("flags", s.flags());
				return row;
			}).toList());
			out.put("previousCandidates", Map.of(
					"input", previousCandidates,
					"included", selected.stream().filter(s -> "PREVIOUS_CANDIDATE".equals(s.selectedBy()))
							.map(Selection::companyId).toList(),
					"excluded", previousExcluded));
			out.put("eligible", rankings.entrySet().stream().collect(Collectors.toMap(
					e -> e.getKey().name(), e -> e.getValue().size(), (a, b) -> a, TreeMap::new)));
			out.put("dataFailed", input.failed().stream().collect(Collectors.toMap(
					ScreeningInput.Failure::companyId, ScreeningInput.Failure::reason, (a, b) -> a, TreeMap::new)));
			out.put("commonExclusions", new TreeMap<>(commonExclusions));
			Map<String, Object> perspective = new LinkedHashMap<>();
			perspectiveExclusions.forEach((p, reasons) -> perspective.put(p.name(), new TreeMap<>(reasons)));
			out.put("perspectiveExclusions", perspective);
			Map<String, Object> capSkips = new LinkedHashMap<>();
			industryCapSkips().forEach((p, skips) -> capSkips.put(p.name(), new TreeMap<>(skips)));
			out.put("industryCapSkips", capSkips);
			Map<String, Object> capSkipped = new LinkedHashMap<>();
			industryCapSkipped.forEach((p, skipped) -> capSkipped.put(p.name(), new TreeMap<>(skipped)));
			out.put("industryCapSkippedCompanies", capSkipped);
			out.put("companies", companyRecords());
			if (shortfall() > 0) {
				out.put("shortfall", Map.of("count", shortfall(), "reason", shortfallReason()));
			}
			return out;
		}

		/** Every screened company, selected or not. Why it is not eligible is in the two exclusion entries. */
		private List<Map<String, Object>> companyRecords() {
			Map<String, Map<String, Object>> perspectives = new HashMap<>();
			rankings.forEach((p, ranked) -> {
				for (int i = 0; i < ranked.size(); i++) {
					Ranked r = ranked.get(i);
					Map<String, Object> row = new LinkedHashMap<>();
					row.put("eligible", true);
					row.put("rank", i + 1);
					row.put("score", r.score());
					row.put("peerGroups", r.peerGroups());
					row.put("components", r.components());
					perspectives.computeIfAbsent(r.companyId(), id -> new LinkedHashMap<>()).put(p.name(), row);
				}
			});
			return input.companies().stream().map(c -> {
				Map<String, Object> byPerspective = perspectives.computeIfAbsent(c.companyId(), id -> new LinkedHashMap<>());
				for (Perspective p : Perspective.values()) {
					byPerspective.putIfAbsent(p.name(), Map.of("eligible", false));
				}
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("companyId", c.companyId());
				row.put("name", c.name());
				row.put("companyType", c.companyType());
				row.put("industryDivision", c.industryDivision());
				row.put("zeroVolumeDays5", c.zeroVolumeDays5());
				row.put("metrics", new TreeMap<>(c.metrics()));
				row.put("perspectives", byPerspective);
				return row;
			}).toList();
		}
	}

	private WeeklyScreening() {}

	static Result select(ScreeningInput input, List<String> previousCandidates) {
		Map<String, Company> companies = new LinkedHashMap<>();
		input.companies().forEach(c -> companies.put(c.companyId(), c));
		Map<String, String> failed = new HashMap<>();
		input.failed().forEach(f -> failed.put(f.companyId(), f.reason()));

		Map<String, List<String>> commonExclusions = new HashMap<>();
		List<Company> pool = new ArrayList<>();
		for (Company company : input.companies()) {
			List<String> reasons = company.commonExclusions();
			if (reasons.isEmpty()) {
				pool.add(company);
			} else {
				commonExclusions.put(company.companyId(), reasons);
			}
		}

		Map<Perspective, Map<String, List<String>>> excluded = new EnumMap<>(Perspective.class);
		Map<Perspective, List<Ranked>> rankings = new EnumMap<>(Perspective.class);
		for (Perspective p : Perspective.values()) {
			excluded.put(p, new HashMap<>());
		}
		rankings.put(Perspective.VALUE, value(pool, excluded.get(Perspective.VALUE)));
		rankings.put(Perspective.QUALITY, quality(pool, excluded.get(Perspective.QUALITY)));
		rankings.put(Perspective.IMPROVEMENT, improvement(pool, excluded.get(Perspective.IMPROVEMENT)));

		Map<String, Selection> selected = new LinkedHashMap<>();
		Map<String, String> previousExcluded = new LinkedHashMap<>();
		for (String companyId : new LinkedHashSet<>(previousCandidates)) {
			if (selected.size() == TARGET) {
				previousExcluded.put(companyId, "TARGET_FULL");
			} else if (failed.containsKey(companyId)) {
				previousExcluded.put(companyId, "DATA_FAILED: " + failed.get(companyId));
			} else if (!companies.containsKey(companyId)) {
				previousExcluded.put(companyId, "NOT_IN_SCREENING_RESPONSE");
			} else if (commonExclusions.containsKey(companyId)) {
				previousExcluded.put(companyId, String.join(",", commonExclusions.get(companyId)));
			} else {
				selected.put(companyId, new Selection(companyId, "PREVIOUS_CANDIDATE", null,
						ranks(companyId, rankings), flags(companyId, rankings)));
			}
		}

		// Round-robin over the three perspectives keeps the remaining slots as even as possible.
		// A perspective that runs out of eligible companies leaves its turns to the others.
		Map<Perspective, Integer> cursor = new EnumMap<>(Perspective.class);
		Map<Perspective, Map<String, Integer>> perIndustry = new EnumMap<>(Perspective.class);
		Map<Perspective, Map<String, List<String>>> capSkipped = new EnumMap<>(Perspective.class);
		for (Perspective p : Perspective.values()) {
			perIndustry.put(p, new HashMap<>());
			capSkipped.put(p, new HashMap<>());
		}
		boolean progressed = true;
		while (selected.size() < TARGET && progressed) {
			progressed = false;
			for (Perspective p : Perspective.values()) {
				if (selected.size() == TARGET) {
					break;
				}
				List<Ranked> ranked = rankings.get(p);
				int i = cursor.getOrDefault(p, 0);
				while (i < ranked.size()) {
					Ranked next = ranked.get(i++);
					if (selected.containsKey(next.companyId())) {
						continue;
					}
					int used = perIndustry.get(p).getOrDefault(next.industry(), 0);
					if (used >= PER_INDUSTRY) {
						capSkipped.get(p).computeIfAbsent(next.industry(), industry -> new ArrayList<>()).add(next.companyId());
						continue;
					}
					perIndustry.get(p).put(next.industry(), used + 1);
					selected.put(next.companyId(), new Selection(next.companyId(), p.name(), i,
							ranks(next.companyId(), rankings), flags(next.companyId(), rankings)));
					progressed = true;
					break;
				}
				cursor.put(p, i);
			}
		}
		return new Result(input, List.copyOf(previousCandidates), List.copyOf(selected.values()), previousExcluded,
				commonExclusions, rankings, excluded, capSkipped);
	}

	// --- 저평가: 업종 상대 순위(B) + 성장 보정(C), 가치 함정 가드 ---

	private static List<Ranked> value(List<Company> pool, Map<String, List<String>> excluded) {
		List<Company> eligible = new ArrayList<>();
		for (Company c : pool) {
			List<String> reasons = new ArrayList<>();
			if (c.industryDivision() == null || c.companyType() == null) {
				reasons.add("MISSING:industry");
			} else {
				List<String> required = new ArrayList<>(c.companyType().valuationMetrics());
				required.addAll(c.companyType().growthMetrics());
				required.add("OPERATING_INCOME");
				required.add("DECLINED_QUARTERS_4Q");
				if (!c.companyType().financial()) {
					required.add("DEBT_RATIO");
					required.add("DEBT_RATIO_CHANGE");
				}
				missing(c, required, reasons);
				if (reasons.isEmpty()) {
					boolean cyclical = c.cyclical();
					if (c.metric("OPERATING_INCOME") < 0) {
						reasons.add("GUARD:OPERATING_LOSS_TTM");
					}
					if (c.metric("DECLINED_QUARTERS_4Q") >= (cyclical ? DECLINED_QUARTERS_GUARD_CYCLICAL : DECLINED_QUARTERS_GUARD)) {
						reasons.add("GUARD:OPERATING_INCOME_DECLINE");
					}
					if (!c.companyType().financial() && c.debtRatioSurged()) {
						reasons.add("GUARD:DEBT_RATIO_SURGE");
					}
					for (String multiple : c.companyType().valuationMetrics()) {
						if (c.metric(multiple) <= 0) {
							reasons.add("NON_POSITIVE:" + multiple);
						}
					}
				}
			}
			record(excluded, c, reasons, eligible);
		}

		Map<String, Double> cheapness = new HashMap<>();
		Map<String, Map<String, PeerGroup>> peerGroups = new HashMap<>();
		Map<String, Map<String, Double>> components = new HashMap<>();
		for (Company c : eligible) {
			peerGroups.put(c.companyId(), new LinkedHashMap<>());
			components.put(c.companyId(), new LinkedHashMap<>());
		}
		Map<String, List<Company>> byModel = eligible.stream()
				.collect(Collectors.groupingBy(c -> String.join("+", c.companyType().valuationMetrics()), TreeMap::new, Collectors.toList()));
		byModel.forEach((modelName, model) -> {
			Map<String, List<Company>> peers = peersByGroup(model);
			List<String> multiples = model.getFirst().companyType().valuationMetrics();
			for (String multiple : multiples) {
				Map<String, Double> overall = percentiles(model, multiple, false);
				Map<String, List<Company>> byGroup = model.stream()
						.collect(Collectors.groupingBy(c -> industryGroup(c, peers)));
				byGroup.forEach((groupName, group) -> {
					Map<String, Double> inGroup = percentiles(peers.get(groupName), multiple, false);
					for (Company c : group) {
						double b = (overall.get(c.companyId()) + inGroup.get(c.companyId())) / 2 / multiples.size();
						cheapness.merge(c.companyId(), b, Double::sum);
						peerGroups.get(c.companyId()).put("model", new PeerGroup(modelName, model.size()));
						peerGroups.get(c.companyId()).put("industry", new PeerGroup(groupName, peers.get(groupName).size()));
						components.get(c.companyId()).put(multiple + ":model", overall.get(c.companyId()));
						components.get(c.companyId()).put(multiple + ":industry", inGroup.get(c.companyId()));
					}
				});
			}
		});
		Map<String, Double> growth = new HashMap<>();
		eligible.stream().collect(Collectors.groupingBy(c -> c.companyType().growthMetrics()))
				.forEach((metrics, group) -> {
					growth.putAll(averagePercentiles(group, metrics.stream().collect(Collectors.toMap(m -> m, m -> true))));
					var peers = new PeerGroup(String.join("+", metrics), group.size());
					group.forEach(c -> peerGroups.get(c.companyId()).put("growth", peers));
					addPercentiles(components, group, metrics);
				});
		cheapness.forEach((id, score) -> components.get(id).put("cheapness", score));
		growth.forEach((id, score) -> components.get(id).put("growth", score));

		return rank(eligible, c -> (cheapness.get(c.companyId()) + growth.get(c.companyId())) / 2,
				c -> peerGroups.get(c.companyId()), c -> components.get(c.companyId()),
				c -> c.cyclical() ? List.of("CYCLICAL") : List.of());
	}

	/**
	 * The companies each one is compared with, by group name: its DART division when at least 8 of the division are on
	 * the same valuation model, otherwise its whole KSIC section when at least 8 are, otherwise the whole model.
	 * The peers include companies that are themselves in a larger division's group; without them, the few left over
	 * would be ranked among themselves and a single one would always come first (B10-04).
	 */
	private static Map<String, List<Company>> peersByGroup(List<Company> model) {
		Map<String, List<Company>> peers = new HashMap<>();
		for (Company c : model) {
			peers.computeIfAbsent("D" + c.industryDivision(), name -> new ArrayList<>()).add(c);
			peers.computeIfAbsent("S" + ksicSection(c.industryDivision()), name -> new ArrayList<>()).add(c);
		}
		peers.values().removeIf(group -> group.size() < MIN_INDUSTRY_GROUP);
		peers.put("ALL", model);
		return peers;
	}

	/** The name of the smallest of those groups the company belongs to. */
	private static String industryGroup(Company company, Map<String, List<Company>> peers) {
		String division = "D" + company.industryDivision();
		String section = "S" + ksicSection(company.industryDivision());
		return peers.containsKey(division) ? division : peers.containsKey(section) ? section : "ALL";
	}

	/** KSIC 10th revision: division (중분류) to section (대분류). */
	static String ksicSection(String division) {
		int d = Integer.parseInt(division);
		if (d <= 3) return "A";
		if (d <= 8) return "B";
		if (d <= 34) return "C";
		if (d == 35) return "D";
		if (d <= 39) return "E";
		if (d <= 42) return "F";
		if (d <= 47) return "G";
		if (d <= 52) return "H";
		if (d <= 56) return "I";
		if (d <= 63) return "J";
		if (d <= 66) return "K";
		if (d <= 68) return "L";
		if (d <= 73) return "M";
		if (d <= 76) return "N";
		if (d <= 84) return "O";
		if (d <= 85) return "P";
		if (d <= 87) return "Q";
		if (d <= 91) return "R";
		if (d <= 96) return "S";
		if (d <= 98) return "T";
		return "U";
	}

	// --- 수익성·건전성: 수준 40 : 안정성 30 : 건전성 20 : 현금 질 10 ---

	private static List<Ranked> quality(List<Company> pool, Map<String, List<String>> excluded) {
		List<Company> roic = new ArrayList<>();
		List<Company> roe = new ArrayList<>();
		for (Company c : pool) {
			List<String> reasons = new ArrayList<>();
			if (c.companyType() == null) {
				reasons.add("MISSING:companyType");
				record(excluded, c, reasons, roic);
				continue;
			}
			if (c.companyType().qualityOnRoe()) {
				missing(c, List.of("ROE_5Y_AVG", "NET_INCOME_POSITIVE_YEARS_5Y", "ROE_RANGE_5Y"), reasons);
				record(excluded, c, reasons, roe);
				continue;
			}
			missing(c, List.of("ROIC_5Y_AVG", "OPERATING_MARGIN_5Y_AVG", "OPERATING_PROFIT_YEARS_5Y",
					"OPERATING_MARGIN_RANGE_5Y", "CFO_NEGATIVE_LAST2"), reasons);
			if (reasons.isEmpty()) {
				if (c.metric("CFO_NEGATIVE_LAST2") >= 2) {
					reasons.add("GUARD:CFO_NEGATIVE_TWO_YEARS");
				}
				Double coverage = c.metric("INTEREST_COVERAGE");
				if (coverage != null && coverage < 1) {
					reasons.add("GUARD:INTEREST_COVERAGE_BELOW_1");
				}
			}
			record(excluded, c, reasons, roic);
		}

		Map<String, Double> scores = new HashMap<>();
		Map<String, List<String>> flags = new HashMap<>();
		Map<String, Map<String, PeerGroup>> peerGroups = new HashMap<>();
		Map<String, Map<String, Double>> components = new HashMap<>();
		// ROIC path
		var level = averagePercentiles(roic, Map.of("ROIC_5Y_AVG", true, "OPERATING_MARGIN_5Y_AVG", true));
		var stability = averagePercentiles(roic, Map.of("OPERATING_PROFIT_YEARS_5Y", true, "OPERATING_MARGIN_RANGE_5Y", false));
		var health = averagePercentiles(roic, Map.of("DEBT_RATIO", false, "INTEREST_COVERAGE", true));
		var cash = averagePercentiles(roic, Map.of("CFO_TO_NET_INCOME_5Y", true, "FCF_POSITIVE_YEARS_5Y", true));
		for (Company c : roic) {
			String id = c.companyId();
			double weighted = 40 * level.get(id) + 30 * stability.get(id);
			double weights = 70;
			List<String> f = new ArrayList<>();
			Map<String, Double> parts = new LinkedHashMap<>();
			parts.put("level", level.get(id));
			parts.put("stability", stability.get(id));
			if (health.containsKey(id)) {
				parts.put("health", health.get(id));
				weighted += 20 * health.get(id);
				weights += 20;
			} else {
				f.add("NO_HEALTH_METRIC");
			}
			if (cash.containsKey(id)) {
				parts.put("cash", cash.get(id));
				weighted += 10 * cash.get(id);
				weights += 10;
			} else {
				f.add("NO_CASH_QUALITY_METRIC");
			}
			scores.put(id, weighted / weights);
			flags.put(id, f);
			peerGroups.put(id, Map.of("path", new PeerGroup("ROIC", roic.size())));
			components.put(id, parts);
		}
		// ROE path (financial and holding companies, first version)
		var roeLevel = averagePercentiles(roe, Map.of("ROE_5Y_AVG", true));
		var roeStability = averagePercentiles(roe, Map.of("NET_INCOME_POSITIVE_YEARS_5Y", true, "ROE_RANGE_5Y", false));
		for (Company c : roe) {
			scores.put(c.companyId(), (40 * roeLevel.get(c.companyId()) + 30 * roeStability.get(c.companyId())) / 70);
			flags.put(c.companyId(), new ArrayList<>(List.of("ROE_PATH")));
			peerGroups.put(c.companyId(), Map.of("path", new PeerGroup("ROE", roe.size())));
			components.put(c.companyId(), Map.of("level", roeLevel.get(c.companyId()),
					"stability", roeStability.get(c.companyId())));
		}

		List<Company> eligible = new ArrayList<>(roic);
		eligible.addAll(roe);
		return rank(eligible, c -> scores.get(c.companyId()), c -> peerGroups.get(c.companyId()),
				c -> components.get(c.companyId()), c -> {
			List<String> f = new ArrayList<>(flags.get(c.companyId()));
			Double ratio = c.metric("NET_INCOME_TO_OPERATING_INCOME");
			// Holding companies book subsidiaries' equity-method income below operating income every year.
			if (ratio != null && ratio > ONE_OFF_INCOME_RATIO && c.companyType() != CompanyType.HOLDING) {
				f.add("ONE_OFF_INCOME_SUSPECTED");
			}
			if (c.cyclical()) {
				f.add("CYCLICAL");
			}
			return f;
		});
	}

	// --- 실적 개선: 영업이익률 변화·매출 증가율·개선 분기 수, 균등 ---

	private static List<Ranked> improvement(List<Company> pool, Map<String, List<String>> excluded) {
		List<Company> eligible = new ArrayList<>();
		for (Company c : pool) {
			List<String> reasons = new ArrayList<>();
			missing(c, List.of("OPERATING_MARGIN_CHANGE_YOY", "REVENUE_GROWTH_YOY", "IMPROVED_QUARTERS_4Q",
					"OPERATING_INCOME", "PROFITABLE_QUARTERS_4Q"), reasons);
			if (reasons.isEmpty() && c.metric("OPERATING_INCOME") < 0 && c.metric("PROFITABLE_QUARTERS_4Q") < 2) {
				reasons.add("GUARD:LOSS_WITHOUT_TURNAROUND");
			}
			record(excluded, c, reasons, eligible);
		}
		var score = averagePercentiles(eligible, Map.of("OPERATING_MARGIN_CHANGE_YOY", true, "REVENUE_GROWTH_YOY", true,
				"IMPROVED_QUARTERS_4Q", true));
		Map<String, Map<String, Double>> components = new HashMap<>();
		eligible.forEach(c -> components.put(c.companyId(), new LinkedHashMap<>()));
		addPercentiles(components, eligible,
				List.of("OPERATING_MARGIN_CHANGE_YOY", "REVENUE_GROWTH_YOY", "IMPROVED_QUARTERS_4Q"));
		Map<String, PeerGroup> all = Map.of("all", new PeerGroup("ALL", eligible.size()));
		return rank(eligible, c -> score.get(c.companyId()), c -> all, c -> components.get(c.companyId()), c -> {
			List<String> f = new ArrayList<>();
			if (c.metric("OPERATING_INCOME") < 0) {
				f.add("TURNAROUND");
			}
			if (c.cyclical()) {
				f.add("CYCLICAL");
				Double percentile = c.metric("OPERATING_MARGIN_PERCENTILE_5Y");
				f.add("OPERATING_MARGIN_PERCENTILE_5Y=" + (percentile == null ? "null" : percentile));
			}
			return f;
		});
	}

	// --- helpers ---

	private static void missing(Company c, List<String> required, List<String> reasons) {
		for (String metric : required) {
			if (c.metric(metric) == null) {
				reasons.add("MISSING:" + metric);
			}
		}
	}

	private static void record(Map<String, List<String>> excluded, Company c, List<String> reasons, List<Company> eligible) {
		if (reasons.isEmpty()) {
			eligible.add(c);
		} else {
			excluded.put(c.companyId(), List.copyOf(reasons));
		}
	}

	/**
	 * Rank percentile in [0, 1], 1 for the best. Equal values share their average rank. Companies whose
	 * value is null are left out (the caller decides whether that metric is required).
	 */
	static Map<String, Double> percentiles(List<Company> group, String metric, boolean higherIsBetter) {
		List<Company> present = group.stream().filter(c -> c.metric(metric) != null)
				.sorted(Comparator.comparingDouble(c -> c.metric(metric))).toList();
		Map<String, Double> out = new HashMap<>();
		int n = present.size();
		int i = 0;
		while (i < n) {
			int j = i;
			double value = present.get(i).metric(metric);
			while (j + 1 < n && present.get(j + 1).metric(metric) == value) {
				j++;
			}
			double ascending = n == 1 ? 1.0 : (i + j) / 2.0 / (n - 1);
			double pct = n == 1 ? 1.0 : higherIsBetter ? ascending : 1 - ascending;
			for (int k = i; k <= j; k++) {
				out.put(present.get(k).companyId(), pct);
			}
			i = j + 1;
		}
		return out;
	}

	/**
	 * Mean percentile over the listed metrics that are present. Absent only when none is present. Added in metric name
	 * order: the order of a sum decides its last digit, and the caller's Map.of has another order in every JVM.
	 */
	static Map<String, Double> averagePercentiles(List<Company> group, Map<String, Boolean> metrics) {
		Map<String, Double> sum = new HashMap<>();
		Map<String, Integer> count = new HashMap<>();
		new TreeMap<>(metrics).forEach((metric, higher) -> percentiles(group, metric, higher).forEach((id, pct) -> {
			sum.merge(id, pct, Double::sum);
			count.merge(id, 1, Integer::sum);
		}));
		Map<String, Double> out = new HashMap<>();
		sum.forEach((id, total) -> out.put(id, total / count.get(id)));
		return out;
	}

	private static void addPercentiles(Map<String, Map<String, Double>> components, List<Company> group, List<String> metrics) {
		for (String metric : metrics) {
			percentiles(group, metric, true).forEach((id, pct) -> components.get(id).put(metric, pct));
		}
	}

	/**
	 * Higher score first; equal scores by companyId ascending (B02 user decision). Rounded first: the same average can
	 * differ in the last digit by what it was added up from, and the tie break would not apply.
	 */
	private static List<Ranked> rank(List<Company> eligible, Function<Company, Double> score,
			Function<Company, Map<String, PeerGroup>> peerGroups, Function<Company, Map<String, Double>> components,
			Function<Company, List<String>> flags) {
		return eligible.stream()
				.map(c -> new Ranked(c.companyId(), Math.rint(score.apply(c) * 1e12) / 1e12, peerGroups.apply(c),
						components.apply(c),
						c.industryDivision() == null ? "UNKNOWN" : c.industryDivision(), List.copyOf(flags.apply(c))))
				.sorted(Comparator.comparingDouble(Ranked::score).reversed().thenComparing(Ranked::companyId))
				.toList();
	}

	private static Map<Perspective, Integer> ranks(String companyId, Map<Perspective, List<Ranked>> rankings) {
		Map<Perspective, Integer> out = new EnumMap<>(Perspective.class);
		rankings.forEach((p, ranked) -> {
			for (int i = 0; i < ranked.size(); i++) {
				if (ranked.get(i).companyId().equals(companyId)) {
					out.put(p, i + 1);
					break;
				}
			}
		});
		return out;
	}

	private static List<String> flags(String companyId, Map<Perspective, List<Ranked>> rankings) {
		LinkedHashSet<String> out = new LinkedHashSet<>();
		rankings.values().forEach(ranked -> ranked.stream().filter(r -> r.companyId().equals(companyId))
				.forEach(r -> out.addAll(r.flags())));
		return List.copyOf(out);
	}
}
