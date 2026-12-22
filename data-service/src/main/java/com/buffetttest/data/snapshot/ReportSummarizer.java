package com.buffetttest.data.snapshot;

import java.util.List;

// 정기보고서 서술 요소 요약 (시스템구조 8절). 실제 구현과의 입출력은 이슈 Q05에서 협의 중이라
// 지금은 원문 발췌 문장을 그대로 쓴다 (결정 기록: 밀리면 "보고서 요약(원문 발췌)").
@FunctionalInterface
interface ReportSummarizer {

	/** section·field는 스냅샷 절 키와 보충 필드(없으면 null). 발췌 문장이 없으면 null */
	String summarize(String section, String field, List<String> lines);

	ReportSummarizer EXCERPTS = (section, field, lines) -> lines.isEmpty() ? null : String.join("\n", lines);
}
