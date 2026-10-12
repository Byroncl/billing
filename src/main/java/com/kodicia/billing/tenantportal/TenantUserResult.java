package com.kodicia.billing.tenantportal;

/** How a portal change ended. Refusals are recorded too: they are what an operator wants to see. */
public enum TenantUserResult {
	/** The change was applied. */
	OK,
	/** Refused with 409: it would have left the tenant without an active OWNER. */
	LAST_OWNER_REFUSED,
	/** Refused with 403: the caller is not an OWNER and touched an OWNER or the OWNER role. */
	OWNER_ONLY_REFUSED
}
