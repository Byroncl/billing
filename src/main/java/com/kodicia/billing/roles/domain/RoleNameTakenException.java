package com.kodicia.billing.roles.domain;

/** The name is already used (case-insensitively) by another role of the same scope and tenant, or by a global role. */
public class RoleNameTakenException extends RoleDomainException {

	public RoleNameTakenException() {
		super("A role with this name already exists.");
	}
}
