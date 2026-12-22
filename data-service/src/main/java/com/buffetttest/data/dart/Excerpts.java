package com.buffetttest.data.dart;

import static com.buffetttest.data.dart.Elements.obj;
import static com.buffetttest.data.dart.ReportDocument.blocks;
import static com.buffetttest.data.dart.ReportDocument.cut;
import static com.buffetttest.data.dart.ReportDocument.linesOf;
import static com.buffetttest.data.dart.ReportDocument.matching;
import static com.buffetttest.data.dart.ReportDocument.text;
import static com.buffetttest.data.dart.ReportDocument.titles;
import static com.buffetttest.data.dart.ReportDocument.union;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import com.buffetttest.data.dart.ReportDocument.Excerpt;
import com.buffetttest.data.dart.ReportDocument.Section;


/**
 * 서술 요소(②④⑤⑥⑦⑧⑩⑪⑬⑭)와 ③⑨⑫의 원문 보충 값의 발췌. 규칙과 분량은 make_sample.py와 같다.
 * presence: 절을 찾지 못했거나 규칙에 맞는 문장이 없으면 NOT_FOUND(없다는 뜻은 아님), 절 본문이 "해당사항 없음"뿐이면 NONE,
 * 비교할 직전 보고서가 없거나 이 종류의 보고서에 기재하지 않는 항목(1·3분기 ⑪)이면 NOT_APPLICABLE.
 */
final class Excerpts {

	private Excerpts() {}

	/** 보고서별 원문과 그 출처 ID */
	record Doc(ReportDocument doc, String sourceId) {}

	private static final Pattern NOTHING = Pattern.compile("^[\\s|\\-()]*(해당\\s*사항\\s*(이\\s*)?없|없습니다|해당\\s*없음)");

	private static final Pattern NOT_IN_THIS_REPORT = Pattern.compile("(분기|반기)보고서에 기재하지 않");

	static List<Map<String, Object>> build(Doc now, Doc annual, Doc previous, boolean consolidated) {
		List<Map<String, Object>> out = new ArrayList<>(segments(now, consolidated));
		out.add(convertibles(now, consolidated));
		out.add(whole(now, "businessOverview", "E04", null, "II", "사업의 개요", 900, 600));
		out.add(operatingTrends(now));
		out.add(rnd(now));
		out.add(industryChanges(now, previous));
		out.add(mdna(annual));
		out.add(internalControl(now, annual));
		// ⑩ 우발부채·소송·보증
		out.add(whole(now, "contingencies", "E10", null, "XI", "우발", 1600, 600));
		// ⑪ 제재: 최신 정기보고서 기준 (결정 기록 2절). 1·3분기보고서는 "기재하지 않음"이라 NOT_APPLICABLE
		out.add(whole(now, "sanctions", "E11", null, "XI", "제재", 800, 300));
		// ⑫ 대주주 등과의 거래
		out.add(whole(now, "governance", "E12", "relatedTransactions", "X", null, 800, 300));
		// ⑬ 공시 진행
		out.add(whole(now, "disclosures", "E13", null, "XI", "공시내용", 600, 300));
		// ⑭ 작성기준일 이후 사항
		out.add(whole(now, "subsequentEvents", "E14", null, "XI", "작성기준일", 700, 300));
		return out;
	}

	/** 절 본문 전체를 분량 안에서 */
	private static Map<String, Object> whole(Doc now, String section, String evidenceId, String field, String chapter,
			String name, int max, int keep) {
		List<Section> sections = now.doc().get(chapter, name);
		return item(section, evidenceId, field, now, sections, cut(titles(chapter, sections), linesOf(text(sections)), max, keep));
	}

	private static List<Section> notes(ReportDocument d, boolean consolidated) {
		return d.get("III", consolidated ? "연결재무제표 주석" : "재무제표 주석");
	}

	/** ② 부문별 실적: 주요 제품 절 + 재무제표 주석의 부문 손익 표 */
	private static List<Map<String, Object>> segments(Doc now, boolean consolidated) {
		ReportDocument d = now.doc();
		List<Section> products = d.get("II", "주요 제품");
		List<Section> notes = notes(d, consolidated);
		String noteText = text(notes);
		List<String> segment = blocks(noteText, "부문.{0,30}(손익|재무정보|재무현황).{0,20}다음", 0, 14, null, 1);
		if (segment.isEmpty()) {
			segment = blocks(noteText, "^\\|? ?(부문 ?)?(별 ?)?영업(이익|손익|손실)", 7, 1, "부문", 1);
		}
		if (segment.isEmpty()) {
			segment = blocks(noteText, "^\\d+\\. ?영업부문", 0, 10, null, 1);
		}
		Excerpt single = cut(List.of(), matching(linesOf(noteText), "단일.{0,10}(보고)? ?부문"), 300, 300);
		return List.of(item("segments", "E02", null, now, products, cut(titles("II", products), linesOf(text(products)), 900, 600)),
				item("segments", "E02", "segmentNotes", now, notes, cut(titles("III", notes), union(single.lines(), segment), 1200, 300)));
	}

	/** ③ 전환사채·신주인수권부사채·교환사채 관련 원문 (미상환 잔액 표는 자금조달 절) */
	private static Map<String, Object> convertibles(Doc now, boolean consolidated) {
		ReportDocument d = now.doc();
		List<Section> notes = notes(d, consolidated);
		List<Section> funding = d.get("III", "자금조달");
		List<Section> after = d.get("XI", "작성기준일");
		String cbWords = "전환사채|신주인수권부|교환사채|전환우선";
		List<String> bondNotes = matching(linesOf(text(notes) + "\n" + text(after)),
				"(전환사채|교환사채|신주인수권부사채|전환우선주).*(발행|미상환|만기|전환가|교환가)|사채의 종류|권면총액|교환가액|전환가액");
		List<Section> cbSections = new ArrayList<>(funding);
		cbSections.addAll(notes);
		cbSections.addAll(after);
		Excerpt cb = cut(union(titles("III", funding), titles("III", notes), titles("XI", after)),
				union(matching(linesOf(text(funding)), cbWords), bondNotes), 1400, 300);
		return item("shareholderReturns", "E03", "convertibles", now, cbSections, cb);
	}

	/** ⑤ 영업 동향: 가동률·가격 문장 + 매출 및 수주 */
	private static Map<String, Object> operatingTrends(Doc now) {
		ReportDocument d = now.doc();
		List<Section> materials = d.get("II", "원재료"), sales = d.get("II", "매출 및 수주");
		List<Section> trendSections = new ArrayList<>(materials);
		trendSections.addAll(sales);
		Excerpt rate = cut(List.of(), matching(linesOf(text(materials)), "가동률|평균가동|가격"), 700, 300);
		Excerpt salesLines = cut(List.of(), linesOf(text(sales)), 900, 500);
		return item("operatingTrends", "E05", null, now, trendSections,
				new Excerpt(union(titles("II", materials), titles("II", sales)), union(rate.lines(), salesLines.lines()),
						rate.truncated() || salesLines.truncated()));
	}

	/** ⑥ 연구개발: 비용 합계, 매출 대비 비율, 임상·기술이전 등 */
	private static Map<String, Object> rnd(Doc now) {
		List<Section> rnd = now.doc().get("II", "주요계약");
		String rndText = text(rnd);
		return item("rnd", "E06", null, now, rnd, cut(titles("II", rnd), union(
				matching(linesOf(rndText), "연구개발비(용)? ?(합계|계|총)"),
				blocks(rndText, "매출액 ?(대비)? ?비율|연구개발비 ?/", 0, 2, null, 1),
				matching(linesOf(rndText), "임상|기술이전|품목허가|승인|마일스톤|개발 완료|양산|라이선스")), 1800, 300));
	}

	/** ⑦ 산업·경쟁 변화: 직전 정기보고서에 없던 문장만 */
	private static Map<String, Object> industryChanges(Doc now, Doc previous) {
		List<Section> other = now.doc().get("II", "기타 참고");
		if (previous == null) {
			return obj("section", "industryChanges", "evidenceId", "E07", "field", null, "sourceIds", List.of(now.sourceId()),
					"presence", "NOT_APPLICABLE", "locations", titles("II", other), "lines", List.of(), "truncated", false);
		}
		Set<String> before = new HashSet<>(linesOf(text(previous.doc().get("II", "기타 참고"))));
		List<String> fresh = linesOf(text(other)).stream()
				.filter(p -> !before.contains(p) && !p.contains("|") && p.length() > 30
						&& Pattern.compile("전망|예상|점유|감소|증가|회복|둔화|경쟁|수요").matcher(p).find())
				.toList();
		Map<String, Object> m = item("industryChanges", "E07", null, now, other, cut(titles("II", other), fresh, 900, 300));
		m.put("sourceIds", List.of(now.sourceId(), previous.sourceId()));
		return m;
	}

	/** ⑧ 경영진단: 최신 사업보고서 IV장 */
	private static Map<String, Object> mdna(Doc annual) {
		List<Section> mdna = annual.doc().get("IV", null);
		return item("mdna", "E08", null, annual, mdna, cut(titles("IV", mdna),
				matching(linesOf(text(mdna)), "(매출|영업이익|영업손실).*(증가|감소|기록)|전망|계획|예상"), 1500, 300));
	}

	/** ⑨ 내부회계관리제도 의견: 최신 보고서에 없으면 사업보고서 */
	private static Map<String, Object> internalControl(Doc now, Doc annual) {
		String opinion = "(내부회계|내부통제).{0,80}(효과적|취약점|적정|발견되지)|내부회계관리제도.{0,10}(감사|검토) ?의견";
		Doc controlDoc = now;
		List<Section> v = now.doc().get("V", null);
		List<String> control = blocks(text(v), opinion, 0, 5, null, 1);
		if (control.isEmpty()) {
			controlDoc = annual;
			v = annual.doc().get("V", null);
			control = blocks(text(v), opinion, 0, 5, null, 1);
		}
		return item("audit", "E09", "internalControlOpinion", controlDoc, v, cut(titles("V", v), control, 1000, 300));
	}

	private static Map<String, Object> item(String section, String evidenceId, String field, Doc doc, List<Section> read, Excerpt e) {
		String presence;
		if (read.isEmpty()) {
			presence = "NOT_FOUND";
		} else if (read.stream().allMatch(s -> NOT_IN_THIS_REPORT.matcher(s.body()).find())) {
			presence = "NOT_APPLICABLE";
		} else if (read.stream().allMatch(s -> s.body().length() < 80 && NOTHING.matcher(s.body()).find())) {
			presence = "NONE";
		} else {
			presence = e.lines().isEmpty() ? "NOT_FOUND" : "PRESENT";
		}
		return obj("section", section, "evidenceId", evidenceId, "field", field, "sourceIds", List.of(doc.sourceId()),
				"presence", presence, "locations", e.locations(),
				"lines", presence.equals("PRESENT") || presence.equals("NOT_APPLICABLE") ? e.lines() : List.of(),
				"truncated", e.truncated());
	}
}
