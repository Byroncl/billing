package com.kodicia.billing.postgres;

import com.kodicia.billing.roles.PermissionEnforcementHttpTest;

/**
 * The platform permission enforcement end to end, unchanged, on real PostgreSQL (the lookup by public id binds a UUID, the
 * grouped statement joins four tables; same Spring context as the other Pg subclasses of the shared support).
 */
@PostgresTest
class PgPermissionEnforcementHttpTest extends PermissionEnforcementHttpTest {
}
