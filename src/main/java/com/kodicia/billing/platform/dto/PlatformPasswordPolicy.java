package com.kodicia.billing.platform.dto;

import java.nio.charset.StandardCharsets;

/** The one password policy of platform users: at least 12 characters, at most 72 UTF-8 bytes (BCrypt's limit). */
public final class PlatformPasswordPolicy {

	public static final int MIN_LENGTH = 12;
	public static final int MAX_BYTES = 72;

	private PlatformPasswordPolicy() {
	}

	public static boolean isAcceptable(String password) {
		return password != null && password.length() >= MIN_LENGTH
				&& password.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES;
	}
}
