package com.kodicia.billing.roles.service;

import com.kodicia.billing.roles.domain.LastSuperAdminException;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.repository.RoleAssignmentRepository;
import com.kodicia.billing.roles.repository.SuperAdminLockRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The rule of the platform: the last ACTIVE holder of SUPER_ADMIN (a holder that is active and not blocked) cannot lose the
 * role, be deactivated or be blocked, by anyone including itself.
 *
 * <p><b>How it holds under concurrency.</b> Every operation that can REDUCE the set of active holders (a role change that
 * removes SUPER_ADMIN from an active holder, a deactivation, a block) calls {@link #protect} INSIDE the transaction that
 * applies the change, and {@code protect} takes the row lock of the SUPER_ADMIN role (JPQL {@code PESSIMISTIC_WRITE} with the
 * lock-timeout hint, see {@link SuperAdminLockRepository}), THEN counts the other active holders with fresh statements,
 * and refuses when there is none. The lock is held until the transaction ends, so two reducers can never both count the
 * other as the remaining holder: the second one waits, then counts after the first one committed. A lock that cannot be taken
 * within {@code kodicia.limits.lock-timeout-ms} is the usual lock timeout (503, nothing written).
 *
 * <p><b>Who needs no lock.</b> A user that does not hold the role, or does not count as active (inactive or blocked), cannot
 * reduce the set, so {@code protect} returns after two cheap reads without taking the lock. That decision is only sound
 * because the CALLER already holds the row lock of the target user (see {@code PlatformUserRepository.findByPublicIdForUpdate}):
 * nobody can grant the role to, activate or unblock that user between the reads and the commit, because each of those
 * changes needs the same user row. Operations that cannot reduce the set at all (activate, unblock, giving roles, names,
 * password) never call this class.
 *
 * <p><b>Lock order</b> (never reversed anywhere): the target USER row first, then the SUPER_ADMIN role row, then anything else.
 * Every transaction touches one platform user, so two reducers never wait for each other in a cycle.
 *
 * <p>The class is not proxied on purpose (no {@code @Transactional} on it; the lock repository requires the transaction): the timeout is a plain field a test can change.
 */
@Component
public class LastSuperAdminGuard {

	private final RoleAssignmentRepository assignments;
	private final SuperAdminLockRepository locks;
	private int timeoutMillis;

	public LastSuperAdminGuard(RoleAssignmentRepository assignments, SuperAdminLockRepository locks,
			@Value("${kodicia.limits.lock-timeout-ms:10000}") int timeoutMillis) {
		this.assignments = assignments;
		this.locks = locks;
		this.timeoutMillis = timeoutMillis;
	}

	/**
	 * Called before an active holder of SUPER_ADMIN is reduced. Precondition: the transaction holds the row lock of the user.
	 *
	 * @throws LastSuperAdminException when the user is the last active holder
	 * @throws org.springframework.dao.PessimisticLockingFailureException when the SUPER_ADMIN row lock times out
	 */
	public void protect(Long platformUserId) {
		if (!assignments.holdsPlatformRole(platformUserId, SystemRoles.PLATFORM_SUPER_ADMIN)) {
			return; // not a holder: cannot reduce the set
		}
		if (!assignments.isPlatformUserActive(platformUserId)) {
			return; // already not counted: reducing it again changes nothing
		}
		if (!locks.lock(SystemRoles.PLATFORM_SUPER_ADMIN, timeoutMillis)) {
			return; // the role row does not exist (a database without the system roles): nobody holds it
		}
		if (assignments.activePlatformHoldersExcluding(SystemRoles.PLATFORM_SUPER_ADMIN, platformUserId) == 0) {
			throw new LastSuperAdminException();
		}
	}
}
