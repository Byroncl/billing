package com.kodicia.billing.roles.domain;

/**
 * The change would leave the platform without an ACTIVE (active and not blocked) holder of SUPER_ADMIN: the last one cannot
 * lose the role, be deactivated or be blocked, by anyone including itself. Mapped to 409 with this fixed text.
 */
public class LastSuperAdminException extends RoleDomainException {

	public static final String MESSAGE = "The last active SUPER_ADMIN cannot lose the role, be deactivated or be blocked.";

	public LastSuperAdminException() {
		super(MESSAGE);
	}
}
