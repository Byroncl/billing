package com.kodicia.billing.roles.domain;

/** A custom role that still has assignments cannot be deleted. */
public class RoleInUseException extends RoleDomainException {

	public RoleInUseException() {
		super("The role is assigned to users and cannot be deleted.");
	}
}
