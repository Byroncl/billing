package com.kodicia.billing.roles.service;

import com.kodicia.billing.roles.domain.LastTenantOwnerException;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.repository.RoleAssignmentRepository;
import com.kodicia.billing.roles.repository.SuperAdminLockRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The tenant twin of {@link LastSuperAdminGuard}: the last ACTIVE (active and not blocked) holder of OWNER in a TENANT cannot
 * lose the role, be deactivated or be blocked, by anyone including itself. A tenant with no OWNER at all is not constrained
 * (only a reduction of the set of active owners is refused), and the owners of another tenant never count.
 *
 * <p>Same design and the same lock order as the platform rule, see {@link LastSuperAdminGuard}: the caller locks the target USER
 * row first; a user that does not hold the role or is not active cannot reduce the set, so no further lock is taken; otherwise
 * the OWNER role row is locked (one global row, held until the transaction ends, so two reducers of ANY tenant serialize on it,
 * which is cheap because these operations are rare) and the OTHER active owners of the same tenant are counted with fresh
 * statements. Not proxied (no {@code @Transactional}): the lock repository requires the caller's transaction.
 */
@Component
public class LastTenantOwnerGuard {

	private final RoleAssignmentRepository assignments;
	private final SuperAdminLockRepository locks;
	private final int timeoutMillis;

	public LastTenantOwnerGuard(RoleAssignmentRepository assignments, SuperAdminLockRepository locks,
			@Value("${kodicia.limits.lock-timeout-ms:10000}") int timeoutMillis) {
		this.assignments = assignments;
		this.locks = locks;
		this.timeoutMillis = timeoutMillis;
	}

	/**
	 * Called before an active owner is reduced. Precondition: the transaction holds the row lock of the user.
	 *
	 * @throws LastTenantOwnerException when the user is the last active owner of its tenant
	 * @throws org.springframework.dao.PessimisticLockingFailureException when the OWNER row lock times out
	 */
	public void protect(Long userId, Long tenantId) {
		if (!assignments.holdsTenantRole(userId, SystemRoles.TENANT_OWNER)) {
			return; // not an owner: cannot reduce the set
		}
		if (!assignments.isTenantUserActive(userId)) {
			return; // already not counted: reducing it again changes nothing
		}
		if (!locks.lock(SystemRoles.TENANT_OWNER, timeoutMillis)) {
			return; // the role row does not exist (a database without the system roles): nobody holds it
		}
		if (assignments.activeTenantHoldersExcluding(SystemRoles.TENANT_OWNER, tenantId, userId) == 0) {
			throw new LastTenantOwnerException();
		}
	}
}
