package com.buffetttest.notification;

import java.time.ZoneId;

/**
 * The channel post of a publication (decision record §30 "채널 메시지 형식"): plain text, one message, the fixed notice at
 * the end (decision record §14, system structure §4-4). A post over Telegram's 4096 characters shortens the evidence
 * excerpts with "…"; their full text is in the report.
 */
final class PublicationMessage {

	static final String NOTICE = "이 정보는 공개 자료를 바탕으로 한 참고용 분석이며, 투자 권유가 아닙니다. "
			+ "투자 판단과 그 결과의 책임은 본인에게 있으며, 원금 손실이 발생할 수 있습니다.";
	/** Telegram's limit for one message, in UTF-16 units as {@link String#length()} counts. */
	static final int MAX_LENGTH = 4096;
	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	private PublicationMessage() {}

	static String text(Publication publication) {
		String full = render(publication, Integer.MAX_VALUE);
		if (full.length() <= MAX_LENGTH) {
			return full;
		}
		int longest = publication.candidates().stream().flatMap(candidate -> candidate.keyEvidence().stream())
				.mapToInt(evidence -> evidence.excerpt().length()).max().orElse(0);
		for (int limit = longest - 1; limit >= 0; limit--) {
			String shortened = render(publication, limit);
			if (shortened.length() <= MAX_LENGTH) {
				return shortened;
			}
		}
		throw PublicationRejected.invalid("the post does not fit one Telegram message");
	}

	private static String render(Publication publication, int excerptLimit) {
		String date = publication.asOf().atZoneSameInstant(KST).toLocalDate().toString();
		StringBuilder text = new StringBuilder();
		if (publication.kind() == Publication.Kind.NO_CANDIDATES) {
			text.append("이번 주 신규 관찰 후보 없음 (").append(date).append(" 기준)\n\n");
		} else {
			text.append("이번 주 관찰 후보 (").append(date).append(" 기준)\n\n");
			int number = 1;
			for (Publication.Candidate candidate : publication.candidates()) {
				text.append(number++).append(". ").append(candidate.name()).append('\n').append(candidate.summary()).append('\n');
				for (Publication.Evidence evidence : candidate.keyEvidence()) {
					text.append("· ").append(shorten(evidence.excerpt(), excerptLimit));
					if (evidence.periodUnit() != null && !evidence.periodUnit().isBlank()) {
						text.append(" (").append(evidence.periodUnit()).append(')');
					}
					text.append('\n');
				}
				text.append('\n');
			}
			text.append("리포트: ").append(publication.reportUrl()).append("\n\n");
		}
		return text.append(NOTICE).toString();
	}

	private static String shorten(String excerpt, int limit) {
		if (excerpt.length() <= limit) {
			return excerpt;
		}
		// Do not split a surrogate pair.
		int end = limit > 0 && Character.isHighSurrogate(excerpt.charAt(limit - 1)) ? limit - 1 : limit;
		return excerpt.substring(0, end) + "…";
	}
}
