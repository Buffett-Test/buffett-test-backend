package com.buffetttest.data.dart;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class ReportDocumentTest {

	private static final String XML = """
			<DOCUMENT><TITLE ATOC="Y">II. 사업의 내용</TITLE>
			<TITLE>1. 사업의 개요</TITLE><P>당사는 반도체를 만듭니다. 매출이 증가했다. 이익도 늘었다.</P>
			<TITLE>6. 주요계약 및 연구개발활동</TITLE><TABLE><TR><TD>연구개발비용 합계</TD><TD>1,000</TD></TR></TABLE>
			<TITLE>III. 재무에 관한 사항</TITLE><P>재무 &amp; 기타</P>
			<TITLE>XI. 그 밖에 투자자 보호를 위하여 필요한 사항</TITLE>
			<TITLE>3. 제재 등과 관련된 사항</TITLE><P>해당사항 없습니다.</P>
			</DOCUMENT>""";

	@Test
	void 절_분해와_발췌() {
		ReportDocument d = new ReportDocument(ReportDocument.sections(XML));
		var overview = d.get("II", "사업의 개요");
		assertEquals(1, overview.size());
		assertEquals(List.of("당사는 반도체를 만듭니다.", "매출이 증가했다.", "이익도 늘었다."),
				ReportDocument.linesOf(ReportDocument.text(overview)));
		assertEquals("연구개발비용 합계 | 1,000 |", ReportDocument.text(d.get("II", "주요계약")));
		assertEquals("재무 & 기타", ReportDocument.text(d.get("III", null)));
		assertEquals(List.of(), d.get("II", "원재료"));

		var cut = ReportDocument.cut(List.of(), List.of("가나다", "가나다", "라마바사"), 5, 300);
		assertEquals(List.of("가나다"), cut.lines());
		assertTrue(cut.truncated());
	}

	@Test
	void 해당사항_없음과_찾지_못함을_구분한다() {
		ReportDocument d = new ReportDocument(ReportDocument.sections(XML));
		var doc = new Excerpts.Doc(d, "S1");
		Map<String, String> presence = new java.util.HashMap<>();
		for (var e : Excerpts.build(doc, doc, doc, null, true)) {
			presence.putIfAbsent(e.get("section") + "/" + e.get("field"), (String) e.get("presence"));
		}
		assertEquals("PRESENT", presence.get("businessOverview/null"));
		assertEquals("PRESENT", presence.get("rnd/null"));
		assertEquals("NONE", presence.get("sanctions/null"));
		assertEquals("NOT_FOUND", presence.get("operatingTrends/null"));
		assertEquals("NOT_APPLICABLE", presence.get("industryChanges/null"));
	}
}
