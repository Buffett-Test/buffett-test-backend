package com.buffetttest.data.snapshot;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

// 스냅샷 스키마 1절: 해시 대상 필드만 정규 JSON으로 써서 SHA-256 앞 16자리에 SN-를 붙인다.
// createdAt·snapshotId는 넣지 않는다. 본문 값은 Map·List·String·Number·Boolean·null만 쓴다.
final class SnapshotId {

	static final List<String> HASHED = List.of("schemaVersion", "companyId", "asOf", "priceDate", "basis",
			"sources", "fieldSources", "sections", "issues");

	private SnapshotId() {}

	static String of(Map<String, ?> body) {
		Map<String, Object> hashed = new HashMap<>();
		for (String k : HASHED) {
			if (body.containsKey(k)) {
				hashed.put(k, body.get(k));
			}
		}
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical(hashed).getBytes(StandardCharsets.UTF_8));
			return "SN-" + HexFormat.of().formatHex(digest).substring(0, 16);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	static String canonical(Object v) {
		StringBuilder out = new StringBuilder();
		write(v, out);
		return out.toString();
	}

	private static void write(Object v, StringBuilder out) {
		switch (v) {
			case null -> out.append("null");
			case Boolean b -> out.append(b);
			case String s -> string(s, out);
			case Number n -> out.append(number(n));
			case List<?> list -> {
				out.append('[');
				for (int i = 0; i < list.size(); i++) {
					if (i > 0) {
						out.append(',');
					}
					write(list.get(i), out);
				}
				out.append(']');
			}
			case Map<?, ?> map -> {
				// 코드 포인트 순서. String.compareTo는 UTF-16 단위라 BMP 밖 문자에서 달라진다
				TreeMap<String, Object> sorted = new TreeMap<>(SnapshotId::compareCodePoints);
				map.forEach((k, val) -> sorted.put((String) k, val));
				out.append('{');
				boolean first = true;
				for (Map.Entry<String, Object> e : sorted.entrySet()) {
					if (!first) {
						out.append(',');
					}
					first = false;
					string(e.getKey(), out);
					out.append(':');
					write(e.getValue(), out);
				}
				out.append('}');
			}
			default -> throw new IllegalArgumentException("스냅샷 본문에 쓸 수 없는 값: " + v.getClass());
		}
	}

	private static int compareCodePoints(String a, String b) {
		return Arrays.compare(a.codePoints().toArray(), b.codePoints().toArray());
	}

	private static String number(Number n) {
		BigDecimal d = n instanceof BigDecimal bd ? bd : new BigDecimal(n.toString());
		return d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString();
	}

	private static void string(String s, StringBuilder out) {
		out.append('"');
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '"' -> out.append("\\\"");
				case '\\' -> out.append("\\\\");
				case '\b' -> out.append("\\b");
				case '\f' -> out.append("\\f");
				case '\n' -> out.append("\\n");
				case '\r' -> out.append("\\r");
				case '\t' -> out.append("\\t");
				default -> {
					if (c < 0x20) {
						out.append(String.format("\\u%04x", (int) c));
					} else {
						out.append(c);
					}
				}
			}
		}
		out.append('"');
	}
}
