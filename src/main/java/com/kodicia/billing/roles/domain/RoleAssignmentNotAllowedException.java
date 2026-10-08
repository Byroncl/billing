package com.kodicia.billing.roles.domain;

/** A role of the wrong scope, or another tenant's custom role, was offered to a user. */
public class RoleAssignmentNotAllowedException extends RoleDomainException {

	public RoleAssignmentNotAllowedException(String message) {
		super(message);
	}
}
