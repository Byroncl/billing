package com.kodicia.billing.transactions.domain;

/** Who asked for a refund: a tenant's API key, or a member of the platform staff (the staff path comes with the roles work). */
public enum RequesterKind {
	API_KEY, PLATFORM_USER
}
