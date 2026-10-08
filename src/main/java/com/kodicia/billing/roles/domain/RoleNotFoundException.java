package com.kodicia.billing.roles.domain;

/** No role has the given public id (or the given scope and name). */
public class RoleNotFoundException extends RoleDomainException {

	public RoleNotFoundException() {
		super("Role not found.");
	}
}
