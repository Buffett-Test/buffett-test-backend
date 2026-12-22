package com.buffetttest.evaluation.report;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Report link tokens (system structure §4-3, §5 "리포트 토큰 서명 키"). A token is the HMAC-SHA256 of the report ID
 * under the signing key, in base64url: it cannot be guessed without the key, and the same report always yields the
 * same link, so a retried publication sends the link already issued. Only the SHA-256 of a token is stored, so a
 * copy of the database does not open any report. Lookup needs only that hash, not the key.
 */
public final class ReportTokens {

	/** 32 bytes of base64url without padding. */
	private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");
	private static final int MIN_KEY_BYTES = 32;

	private final byte[] key;

	/** @param base64Key the signing key in base64 or base64url; blank when this service does not issue reports */
	public ReportTokens(String base64Key) {
		if (base64Key == null || base64Key.isBlank()) {
			key = null;
			return;
		}
		byte[] decoded;
		try {
			decoded = Base64.getMimeDecoder().decode(base64Key.strip().replace('-', '+').replace('_', '/'));
		} catch (IllegalArgumentException ex) {
			throw new IllegalArgumentException("The report token key is not base64");
		}
		if (decoded.length < MIN_KEY_BYTES) {
			throw new IllegalArgumentException("The report token key needs at least " + MIN_KEY_BYTES + " bytes");
		}
		key = decoded;
	}

	boolean canIssue() {
		return key != null;
	}

	public String token(String reportId) {
		if (key == null) {
			throw new IllegalStateException("No report token key is configured");
		}
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(key, "HmacSHA256"));
			byte[] digest = mac.doFinal(("buffett-report-token:v1:" + reportId).getBytes(StandardCharsets.UTF_8));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
		} catch (GeneralSecurityException ex) {
			throw new IllegalStateException("HmacSHA256 is unavailable", ex);
		}
	}

	/** Anything that is not a token this service could have minted is rejected before the database is asked. */
	static boolean wellFormed(String token) {
		return token != null && FORMAT.matcher(token).matches();
	}

	static byte[] hash(String token) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is unavailable", ex);
		}
	}
}
