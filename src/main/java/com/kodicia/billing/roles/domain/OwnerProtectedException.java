package com.kodicia.billing.roles.domain;

/**
 * A tenant portal caller that is not an OWNER tried to change an OWNER, or to give or remove the OWNER role. Without this rule a
 * user holding only {@code users:write} (an ADMIN) could lock the owners out, and one holding only {@code roles:write} could
 * make itself an owner. Mapped to 403 with this fixed text.
 */
public class OwnerProtectedException extends RoleDomainException {

	public static final String MESSAGE = "Only an OWNER can change an OWNER or give or remove the OWNER role.";

	public OwnerProtectedException() {
		super(MESSAGE);
	}
}
