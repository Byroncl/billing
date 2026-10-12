package com.kodicia.billing.postgres;

import com.kodicia.billing.tenantportal.TenantUserManagementHttpTest;

/** Users and roles managed from the tenant portal (permissions, scoping, OWNER protection) on real PostgreSQL. */
@PostgresTest
class PgTenantUserManagementHttpTest extends TenantUserManagementHttpTest {
}
