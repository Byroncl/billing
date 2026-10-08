package com.kodicia.billing.roles.domain;

import java.util.UUID;

/**
 * The fixed public identifiers of the eight system roles. They are stable system identifiers, not random: migration V27
 * inserts the rows with exactly these literals (a UUID function is not portable between H2 and PostgreSQL) and the
 * startup sync recreates a missing row with the same value. {@code RolesBackfillV27Test} checks that the SQL literals
 * and these constants agree.
 */
public final class SystemRoles {

	public static final UUID PLATFORM_SUPER_ADMIN = UUID.fromString("00000000-0000-4000-8000-00000000a001");
	public static final UUID PLATFORM_SUPPORT = UUID.fromString("00000000-0000-4000-8000-00000000a002");
	public static final UUID PLATFORM_FINANCE = UUID.fromString("00000000-0000-4000-8000-00000000a003");
	public static final UUID PLATFORM_READ_ONLY = UUID.fromString("00000000-0000-4000-8000-00000000a004");
	public static final UUID TENANT_OWNER = UUID.fromString("00000000-0000-4000-8000-00000000b001");
	public static final UUID TENANT_ADMIN = UUID.fromString("00000000-0000-4000-8000-00000000b002");
	public static final UUID TENANT_FINANCE = UUID.fromString("00000000-0000-4000-8000-00000000b003");
	public static final UUID TENANT_VIEWER = UUID.fromString("00000000-0000-4000-8000-00000000b004");

	private SystemRoles() {
	}
}
