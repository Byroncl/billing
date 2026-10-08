package com.kodicia.billing.roles.domain;

/** A role definition that breaks a rule: name, description, scope/tenant combination or permissions of another scope. */
public class InvalidRoleException extends RoleDomainException {

	public InvalidRoleException(String message) {
		super(message);
	}
}
