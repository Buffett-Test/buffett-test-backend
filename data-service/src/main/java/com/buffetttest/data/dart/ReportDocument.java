package com.buffetttest.data.dart;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;

/**
 * 정기보고서 원문(document.xml)을 &lt;TITLE&gt; 기준 절로 나누고 규칙으로 발췌한다. make_sample.py의 to_sections·get·cut·hits·blocks를 옮겼다.
 * 발췌는 요약이 아니라 원문 문장이다. 요약은 ReportSummarizer가 이 발췌를 받아 만든다.
 */
final class ReportDocument {

	record Section(String title, String body) {}

	/** 발췌 결과: 실제로 읽은 절 제목, 발췌 문장, 분량 상한에서 잘렸는지 */
	record Excerpt(List<String> locations, List<String> lines, boolean truncated) {}

	private final List<Section> sections;

	ReportDocument(List<Section> sections) {
		this.sections = sections;
	}

	/** ZIP에는 감사보고서 등 첨부 XML도 들어 있다. 본문은 {접수번호}.xml */
	static ReportDocument fromZip(byte[] zip, String rceptNo) {
		try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
			for (var e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
				if (e.getName().equals(rceptNo + ".xml")) {
					return new ReportDocument(sections(decode(in.readAllBytes())));
				}
			}
			throw new IllegalStateException("원문 ZIP에 본문 없음: " + rceptNo);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** UTF-8이 아니면 CP949 (옛 보고서) */
	static String decode(byte[] raw) {
		try {
			return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
		} catch (CharacterCodingException e) {
			return new String(raw, Charset.forName("MS949"));
		}
	}

	private static final Pattern TITLE = Pattern.compile("<TITLE[^>]*>(.*?)</TITLE>", Pattern.DOTALL);
	private static final Pattern ENTITY = Pattern.compile("&(#\\d+|#x[0-9a-fA-F]+|amp|lt|gt|quot|apos|nbsp);");

	static List<Section> sections(String xml) {
		Matcher m = TITLE.matcher(xml);
		StringBuilder sb = new StringBuilder();
		while (m.find()) {
			m.appendReplacement(sb, Matcher.quoteReplacement("\n§" + m.group(1).replaceAll("\\s+", " ") + "\n"));
		}
		m.appendTail(sb);
		String x = sb.toString()
				.replaceAll("</(TD|TH|TE|TU)>", " | ")
				.replaceAll("</(TR|P)>", "\n")
				.replaceAll("<[^>]+>", "");
		x = unescape(x)
				.replaceAll("[ \\t\\u00a0]+", " ")
				.replaceAll("\\| ?\\n(?=[^§\\n]{0,40}\\|)", "| ") // 표 칸마다 끊긴 줄 잇기
				.replaceAll("\\n\\s*\\n+", "\n");
		List<Section> out = new ArrayList<>();
		String[] parts = x.split("\n§");
		for (int i = 1; i < parts.length; i++) {
			int nl = parts[i].indexOf('\n');
			String title = nl < 0 ? parts[i] : parts[i].substring(0, nl);
			String body = nl < 0 ? "" : parts[i].substring(nl + 1);
			out.add(new Section(title.strip(), body.strip()));
		}
		return out;
	}

	static String unescape(String s) {
		Matcher m = ENTITY.matcher(s);
		StringBuilder sb = new StringBuilder();
		while (m.find()) {
			String e = m.group(1);
			String r = switch (e) {
				case "amp" -> "&";
				case "lt" -> "<";
				case "gt" -> ">";
				case "quot" -> "\"";
				case "apos" -> "'";
				case "nbsp" -> " ";
				default -> new String(Character.toChars(e.startsWith("#x")
						? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1))));
			};
			m.appendReplacement(sb, Matcher.quoteReplacement(r));
		}
		m.appendTail(sb);
		return sb.toString();
	}

	private static final Pattern CHAPTER = Pattern.compile("[IVX]+\\. .*");

	/** 대목차(로마 숫자) 아래 제목에 name이 들어간 소목차들. name이 null이면 대목차 전체 */
	List<Section> get(String chapter, String name) {
		boolean inside = false;
		List<Section> got = new ArrayList<>();
		for (Section s : sections) {
			if (CHAPTER.matcher(s.title()).matches()) {
				inside = s.title().startsWith(chapter + ". ");
				if (inside && name == null) {
					got.add(s);
				}
				continue;
			}
			if (inside && (name == null || s.title().contains(name))) {
				got.add(s);
			}
		}
		return got;
	}

	static String text(List<Section> got) {
		return String.join("\n", got.stream().map(Section::body).toList());
	}

	static List<String> titles(String chapter, List<Section> got) {
		return got.stream().map(s -> s.title().startsWith(chapter + ". ") ? s.title() : chapter + ". " + s.title()).toList();
	}

	/** 줄바꿈과 "다." 뒤에서 나눈다 */
	static List<String> linesOf(String text) {
		List<String> out = new ArrayList<>();
		for (String p : text.split("\\n|(?<=다\\.)")) {
			if (!p.strip().isEmpty() && !p.replaceAll("[ |]", "").isEmpty()) {
				out.add(p.strip());
			}
		}
		return out;
	}

	private static final Pattern BOILERPLATE = Pattern.compile("예측 ?정보|조직도|\\.jpg");

	/** 중복과 고정 문구를 빼고 분량 상한(cap 글자)까지. 한 줄은 width 글자까지 */
	static Excerpt cut(List<String> locations, List<String> lines, int cap, int width) {
		Set<String> seen = new HashSet<>();
		List<String> got = new ArrayList<>();
		int size = 0;
		for (String p : lines) {
			p = p.replaceAll("(\\| ){2,}", "| ");
			p = p.substring(0, Math.min(p.length(), width));
			if (seen.contains(p) || BOILERPLATE.matcher(p).find()) {
				continue;
			}
			seen.add(p);
			if (size + p.length() > cap) {
				return new Excerpt(locations, got, true);
			}
			got.add(p);
			size += p.length();
		}
		return new Excerpt(locations, got, false);
	}

	static List<String> matching(List<String> lines, String pattern) {
		Pattern p = Pattern.compile(pattern);
		return lines.stream().filter(l -> p.matcher(l).find()).toList();
	}

	/** pattern에 맞는 줄과 앞(before)·뒤(after) 줄. need가 있으면 앞쪽 줄에 그 말이 있을 때만. limit개 블록까지 */
	static List<String> blocks(String text, String pattern, int before, int after, String need, int limit) {
		List<String> lines = linesOf(text), got = new ArrayList<>();
		Pattern p = Pattern.compile(pattern), n = need == null ? null : Pattern.compile(need);
		int end = 0;
		for (int i = 0; i < lines.size(); i++) {
			if (i < end || !p.matcher(lines.get(i)).find()) {
				continue;
			}
			List<String> prior = lines.subList(Math.max(0, i - before), i);
			if (n != null && prior.stream().noneMatch(x -> n.matcher(x).find())) {
				continue;
			}
			end = i + after + 1;
			got.addAll(lines.subList(Math.max(0, i - before), Math.min(end, lines.size())));
			if (--limit == 0) {
				break;
			}
		}
		return got;
	}

	/** 순서를 지키며 합친다 */
	@SafeVarargs
	static List<String> union(List<String>... lists) {
		Set<String> out = new LinkedHashSet<>();
		for (List<String> l : lists) {
			out.addAll(l);
		}
		return List.copyOf(out);
	}
}
