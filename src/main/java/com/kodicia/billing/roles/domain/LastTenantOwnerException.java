package com.kodicia.billing.roles.domain;

/**
 * The change would leave the tenant without an ACTIVE (active and not blocked) OWNER: the last one cannot lose the role, be
 * deactivated or be blocked, by anyone including itself. The twin of {@link LastSuperAdminException}, per tenant. Mapped to 409
 * with this fixed text.
 */
public class LastTenantOwnerException extends RoleDomainException {

	public static final String MESSAGE = "The last active OWNER of the tenant cannot lose the role, be deactivated or be blocked.";

	public LastTenantOwnerException() {
		super(MESSAGE);
	}
}
