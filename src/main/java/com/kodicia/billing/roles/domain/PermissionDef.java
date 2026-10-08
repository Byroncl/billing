package com.kodicia.billing.roles.domain;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One permission as the CODE declares it: {@code resource:action} in lower case, a scope and a fixed English
 * description. The database mirrors these at startup ({@code PermissionCatalogSync}).
 */
public record PermissionDef(PermissionScope scope, String code, String description) {

	/** {@code resource:action}, lower-case letters and hyphens only; a DB CHECK with a regex is not portable. */
	public static final Pattern CODE_PATTERN = Pattern.compile("[a-z-]+:[a-z-]+");
	public static final int MAX_CODE_LENGTH = 64;
	public static final int MAX_DESCRIPTION_LENGTH = 255;

	public PermissionDef {
		Objects.requireNonNull(scope, "scope");
		if (code == null || code.length() > MAX_CODE_LENGTH || !CODE_PATTERN.matcher(code).matches()) {
			throw new IllegalArgumentException("A permission code must match [a-z-]+:[a-z-]+ and have at most "
					+ MAX_CODE_LENGTH + " characters");
		}
		if (description == null || description.isBlank() || description.length() > MAX_DESCRIPTION_LENGTH) {
			throw new IllegalArgumentException("A permission description is required and has at most "
					+ MAX_DESCRIPTION_LENGTH + " characters");
		}
	}

	/** True for an action that only reads ({@code ...:read}). */
	public boolean isRead() {
		return code.endsWith(":read");
	}
}
