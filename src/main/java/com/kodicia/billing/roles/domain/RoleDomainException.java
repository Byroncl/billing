package com.kodicia.billing.roles.domain;

/**
 * Base of every rule violation of the roles domain. The messages are fixed text (never user input echoed back, never an
 * internal id). T40b maps the subclasses to HTTP: not found 404, invalid and not allowed 422, taken, in use and system
 * role 409.
 */
public abstract class RoleDomainException extends RuntimeException {

	protected RoleDomainException(String message) {
		super(message);
	}
}
