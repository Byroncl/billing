package com.kodicia.billing.postgres;

import com.kodicia.billing.roles.TenantPermissionEnforcementHttpTest;

/**
 * The tenant permission enforcement on real PostgreSQL: one statement per request over the real driver, fail closed with
 * the permission tables empty, and deny by default for a handler registered at run time. Same Pg Spring context as the
 * other subclasses (no new context).
 */
@PostgresTest
class PgTenantPermissionEnforcementHttpTest extends TenantPermissionEnforcementHttpTest {
}
