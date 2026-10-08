package com.kodicia.billing.postgres;

import com.kodicia.billing.roles.RoleAuditRollbackTest;

/** Same-transaction audit semantics with real commits and rollbacks, on real PostgreSQL. */
@PostgresTest
class PgRoleAuditRollbackTest extends RoleAuditRollbackTest {
}
