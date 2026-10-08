package com.kodicia.billing.postgres;

import com.kodicia.billing.roles.RoleAssignmentIdempotencyTest;

/**
 * Identical grants and assignments from several real threads inside transactions on real PostgreSQL, where a failed
 * duplicate insert would abort the transaction.
 */
@PostgresTest
class PgRoleAssignmentIdempotencyTest extends RoleAssignmentIdempotencyTest {
}
