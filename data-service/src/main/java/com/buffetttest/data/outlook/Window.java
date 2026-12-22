package com.buffetttest.data.outlook;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/** asOf 직전 7일. 날짜만 있는 자료(관보)는 asOf 날짜 전날까지, 시각이 있는 자료는 asOf 전까지 */
record Window(OffsetDateTime asOf) {

	static final ZoneOffset KST = ZoneOffset.ofHours(9);
	static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");

	String from() {
		return asOf.atZoneSameInstant(KST).toLocalDate().minusDays(7).toString();
	}

	String to() {
		return asOf.atZoneSameInstant(KST).toLocalDate().minusDays(1).toString();
	}

	boolean has(String publishedAt) {
		if (publishedAt.length() == 10) {
			return publishedAt.compareTo(from()) >= 0 && publishedAt.compareTo(to()) <= 0;
		}
		OffsetDateTime t = OffsetDateTime.parse(publishedAt);
		return !t.isBefore(asOf.minusDays(7)) && t.isBefore(asOf);
	}
}
