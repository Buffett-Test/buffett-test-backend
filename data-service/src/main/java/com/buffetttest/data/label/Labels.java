package com.buffetttest.data.label;

import static com.buffetttest.data.dart.Elements.obj;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A06 종목 라벨의 후처리(CompanyLabeler API 3절, 결정 기록 25절). 워커는 부문마다 라벨과 원문 매출 인용만 주고,
 * 인용 확인·비중·상위 3개·기업 유형은 여기서 정한다.
 */
public final class Labels {

	/** 사업 부문 표준 라벨 34개, 기타 포함 (결정 기록 25·33절) */
	static final List<String> SET = List.of("반도체", "반도체 장비·소재", "전자부품", "디스플레이", "가전·휴대폰", "통신장비", "2차전지",
			"전력기기·전선", "기계·로봇", "자동차·부품", "조선", "방산·항공우주", "철강·비철금속", "화학", "정유·에너지", "전력·가스", "건설·건자재",
			"제약", "바이오", "의료기기", "화장품·생활용품", "음식료·담배", "의류·레저·생활서비스", "유통·상사", "운송·물류",
			"소프트웨어·IT서비스", "게임", "인터넷·플랫폼", "미디어·엔터", "통신서비스", "은행", "증권·자산운용", "보험", "기타");

	/** 사이클 라벨: 결정 기록 12절의 반도체·화학·철강·조선·해운·정유·건설에 대응 */
	static final Set<String> CYCLICAL = Set.of("반도체", "화학", "철강·비철금속", "조선", "운송·물류", "정유·에너지", "건설·건자재");

	private static final double MIN_SHARE = 0.10;
	private static final int MAX_LABELS = 3;

	private Labels() {}

	/**
	 * segments: 워커 응답의 segments. evidence: evidenceId → 요청에 보낸 발췌 원문.
	 * 반환: labels [{label, share, segments}], evidence(워커 부문 + verified), issues
	 */
	static Map<String, Object> select(List<Map<String, Object>> segments, Map<String, String> evidence) {
		List<String> issues = new ArrayList<>();
		Map<String, Map<String, Object>> byLabel = new LinkedHashMap<>();
		Set<String> units = new java.util.HashSet<>();
		List<Map<String, Object>> evidenceOut = new ArrayList<>();
		boolean partial = false;
		for (Map<String, Object> s : segments) {
			String label = (String) s.get("label"), name = (String) s.get("segmentName");
			var e = new LinkedHashMap<>(s);
			e.put("verified", verified(s, evidence) != null);
			evidenceOut.add(e);
			if (!SET.contains(label)) {
				issues.add("표준 목록에 없는 라벨 버림: " + label + " (" + name + ")");
				continue;
			}
			BigDecimal revenue = verified(s, evidence);
			if (revenue == null && s.get("revenue") != null) {
				issues.add("매출 인용을 원문에서 확인하지 못함: " + name);
			}
			// 확인 못 한 부문이 하나라도 있으면(음수 조정 행 제외) 일부 부문만으로 비중이 부풀므로 비중을 내지 않는다
			if (revenue == null && !isAdjustment((String) s.get("revenue"))) {
				partial = true;
			}
			var l = byLabel.computeIfAbsent(label, k -> new LinkedHashMap<>(Map.of("label", k, "segments", new ArrayList<String>())));
			@SuppressWarnings("unchecked")
			List<String> names = (List<String>) l.get("segments");
			names.add(name);
			// 내부거래 제거 같은 음수(△) 조정 행은 비중 합계에 넣지 않는다
			if (revenue != null && revenue.signum() > 0) {
				l.merge("revenue", revenue, (a, b) -> ((BigDecimal) a).add((BigDecimal) b));
				units.add((String) s.get("unit"));
			}
		}
		BigDecimal total = byLabel.values().stream().map(l -> (BigDecimal) l.get("revenue")).filter(Objects::nonNull)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
		// ponytail: 비중 분모는 부문 매출의 합(연결 조정 무시). 전체 매출 대비가 필요하면 요소 ①의 매출로 바꾼다
		boolean shares = !partial && units.size() == 1 && total.signum() > 0;
		List<Map<String, Object>> labels = new ArrayList<>();
		for (var l : byLabel.values()) {
			BigDecimal r = (BigDecimal) l.remove("revenue");
			Double share = shares ? (r == null ? 0.0 : r.doubleValue() / total.doubleValue()) : null;
			if (share == null || share >= MIN_SHARE) {
				labels.add(obj("label", l.get("label"), "share", share, "segments", l.get("segments")));
			}
		}
		if (shares) {
			labels.sort(Comparator.comparingDouble((Map<String, Object> l) -> (Double) l.get("share")).reversed());
		}
		return obj("labels", labels.subList(0, Math.min(MAX_LABELS, labels.size())), "evidence", evidenceOut, "issues", issues);
	}

	/** 인용이 원문에 있고 매출 숫자가 인용에 있을 때만 매출 값 */
	private static BigDecimal verified(Map<String, Object> s, Map<String, String> evidence) {
		String revenue = (String) s.get("revenue"), quote = (String) s.get("quote");
		String text = evidence.get((String) s.get("evidenceId"));
		if (revenue == null || quote == null || text == null || !quote.contains(revenue) || !squash(text).contains(squash(quote))) {
			return null;
		}
		String digits = revenue.replaceAll("[^0-9.]", "");
		return digits.isEmpty() ? null : isAdjustment(revenue) ? new BigDecimal(digits).negate() : new BigDecimal(digits);
	}

	/** 음수(△·-·괄호) 매출은 내부거래 제거 같은 조정 행 */
	private static boolean isAdjustment(String revenue) {
		return revenue != null && revenue.strip().matches("^[△\\-(].*");
	}

	private static String squash(String s) {
		return s.replaceAll("\\s+", " ").strip();
	}

	/** 일반·사이클만 라벨로 바꾼다(비중 1위 라벨이 사이클이면 CYCLICAL). 그 밖의 유형, 라벨 없음, 1위가 기타면 업종코드 규칙 그대로 */
	public static String companyType(String dartType, List<Map<String, Object>> labels) {
		if (!"GENERAL".equals(dartType) && !"CYCLICAL".equals(dartType) || labels.isEmpty() || "기타".equals(labels.getFirst().get("label"))) {
			return dartType;
		}
		return CYCLICAL.contains(labels.getFirst().get("label")) ? "CYCLICAL" : "GENERAL";
	}
}
