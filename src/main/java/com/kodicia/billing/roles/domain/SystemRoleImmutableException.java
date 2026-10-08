package com.kodicia.billing.roles.domain;

/** System roles are defined by the code: they can never be updated or deleted through the service. */
public class SystemRoleImmutableException extends RoleDomainException {

	public SystemRoleImmutableException() {
		super("System roles cannot be changed or deleted.");
	}
}
