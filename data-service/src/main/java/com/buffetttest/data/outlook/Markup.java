package com.buffetttest.data.outlook;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** 외부에서 받은 HTML·XML에서 글자 꺼내기 */
final class Markup {

	private Markup() {}

	private static final Pattern NUMERIC = Pattern.compile("&#(?:(\\d+)|x([0-9a-fA-F]+));");

	/** HTML에서 글자만 남겨 max자까지 */
	static String text(String html, int max) {
		String t = html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ").replaceAll("<[^>]+>", " ")
				.replace("&nbsp;", " ").replace("&#160;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
				.replace("&quot;", "\"");
		t = NUMERIC.matcher(t).replaceAll(m -> Matcher.quoteReplacement(
				Character.toString(m.group(1) != null ? Integer.parseInt(m.group(1)) : Integer.parseInt(m.group(2), 16)))); // $ 같은 문자도 그대로
		t = t.replace("\u00a0", " ").replaceAll("\\s+", " ").trim();
		return t.length() <= max ? t : t.substring(0, max).trim();
	}

	/** 외부에서 받은 XML이라 DOCTYPE을 막는다 */
	static List<Element> elements(String xml, String tag) {
		try {
			DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
			f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
			NodeList l = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.strip().getBytes(StandardCharsets.UTF_8))).getElementsByTagName(tag);
			List<Element> out = new ArrayList<>();
			for (int i = 0; i < l.getLength(); i++) {
				out.add((Element) l.item(i));
			}
			return out;
		} catch (Exception ex) {
			throw new IllegalArgumentException("XML 해석 실패", ex);
		}
	}

	static String tag(Element e, String name) {
		NodeList l = e.getElementsByTagName(name);
		return l.getLength() == 0 ? "" : l.item(0).getTextContent().strip();
	}
}
