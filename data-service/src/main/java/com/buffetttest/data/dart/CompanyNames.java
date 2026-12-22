package com.buffetttest.data.dart;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** 다르게 적힌 같은 회사 이름 맞추기 */
final class CompanyNames {

	private CompanyNames() {}

	/**
	 * 회사명 비교 키들. 주석 표시((*1,4)), 주식 종류(보통주), 법인 표기를 지우고, 한글로 적은 영문 약자(엘지·에스케이·씨제이)를
	 * 영문으로 바꾼다. 약자가 어디서 끝나는지 모르므로(엘지유플러스 = LG유플러스, 씨제이이엔엠 = CJ ENM) 끊는 위치마다 키를 만든다.
	 * DART 회사명과 타법인출자현황의 투자처 이름에 똑같이 쓰고, 키가 하나라도 겹치면 같은 회사
	 */
	static Set<String> keys(String name) {
		String s = name.replaceAll("\\(\\*[\\d,]*\\)|\\(주\\d*\\)|\\*\\d*\\)?|\\([^()]*상장\\)|\\(?보통주\\)?|㈜|주식회사|\\s", "");
		Set<String> out = new LinkedHashSet<>();
		out.add(s); // 첫 키는 바꾸지 않은 이름(디지아이가 DGI보다 디지아이에 먼저 맞도록)
		latin(s, 0, "", out);
		return out.stream().map(String::toLowerCase).collect(Collectors.toCollection(LinkedHashSet::new));
	}

	/** 긴 이름부터. 앤은 &(케이티앤지 = KT&G) */
	private static final String[][] LETTERS = {{"더블유", "w"}, {"에이치", "h"}, {"에이", "a"}, {"에프", "f"}, {"에스", "s"},
			{"엑스", "x"}, {"브이", "v"}, {"아이", "i"}, {"제이", "j"}, {"케이", "k"}, {"제트", "z"}, {"와이", "y"}, {"비", "b"},
			{"씨", "c"}, {"디", "d"}, {"이", "e"}, {"지", "g"}, {"엘", "l"}, {"엠", "m"}, {"엔", "n"}, {"오", "o"}, {"피", "p"},
			{"큐", "q"}, {"알", "r"}, {"티", "t"}, {"유", "u"}, {"앤", "&"}};

	/** 영문 글자 이름이 두 개 이상 이어진 곳만 영문으로(이마트·에스원처럼 하나뿐이면 그대로). 이어진 곳마다 2개 이상 어디서 끊어도 키 */
	private static void latin(String s, int from, String done, Set<String> out) {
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
}
