package com.kodicia.billing.transactions.domain;

/** Who asked for a refund: a tenant's API key, a member of the platform staff, or a user of the tenant portal. */
public enum RequesterKind {
	API_KEY, PLATFORM_USER, TENANT_USER
}
