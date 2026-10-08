package com.kodicia.billing.roles.domain;

/** The platform user or tenant user to assign a role to does not exist. */
public class RoleUserNotFoundException extends RoleDomainException {

	public RoleUserNotFoundException() {
		super("User not found.");
	}
}
