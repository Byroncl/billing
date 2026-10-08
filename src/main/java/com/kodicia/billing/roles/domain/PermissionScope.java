package com.kodicia.billing.roles.domain;

/**
 * The audience of a permission or a role: {@code PLATFORM} for Kodicia staff, {@code TENANT} for a tenant's users. The
 * database stores the name; the set is enforced here (and by the composite foreign keys that tie a role to permissions
 * of ITS scope), not by a CHECK with a list.
 */
public enum PermissionScope {
	PLATFORM, TENANT
}
