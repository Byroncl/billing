package com.kodicia.billing.tenantportal;

/**
 * What a tenant user did to another user (or itself) through the portal. A closed set: the names are the label values of the
 * {@code kodicia.tenant.user.actions} counter and the {@code action} field of the log line (a test keeps the metric
 * pre-registration in step).
 */
public enum TenantUserAction {
	USER_CREATE, USER_UPDATE, USER_ACTIVATE, USER_DEACTIVATE, USER_BLOCK, USER_UNBLOCK, ROLE_ASSIGN, ROLE_UNASSIGN
}
