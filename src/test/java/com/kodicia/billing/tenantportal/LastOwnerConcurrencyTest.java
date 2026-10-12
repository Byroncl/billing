package com.kodicia.billing.tenantportal;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.users.domain.User;
import java.util.ArrayList;
import java.util.List;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.service.RoleService;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The last-OWNER rule under REAL concurrency: two owners of one tenant, simultaneous demotions, deactivations and blocks of both
 * from real threads against committed data (H2 here, PostgreSQL in the Pg subclass). Whatever the interleaving, EXACTLY ONE owner
 * ends reduced and one stays: the other request answers 409. The tenant is created by this test (the rule is per tenant, so no
 * other data is disturbed) and removed afterwards.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class LastOwnerConcurrencyTest extends TenantUsersTestSupport {

	private enum Kind {
		DEMOTE, DEACTIVATE, BLOCK
	}

	@Autowired
	PlatformTransactionManager transactionManager;
	@Autowired
	RoleService roleService;

	private final List<Role> customRoles = new ArrayList<>();
	private final List<Tenant> tenants = new ArrayList<>();
	private final List<User> users = new ArrayList<>();

	@AfterEach
	void cleanUp() {
		for (User user : users) {
			// the staff role changes of this test are audited and COMMITTED (no surrounding transaction): leave no row behind
			sql.update("delete from admin_audit_log where target_public_id = ?", user.getPublicId());
			sql.update("delete from user_roles where user_id = ?", user.getId());
			sql.update("delete from users where id = ?", user.getId());
		}
		for (Role role : customRoles) {
			sql.update("delete from roles where public_id = ?", role.publicId());
		}
		for (Tenant tenant : tenants) {
			sql.update("delete from tenants where id = ?", tenant.getId());
		}
	}

	private int perform(Kind kind, Tenant tenant, User target) throws Exception {
		return switch (kind) {
			case DEMOTE -> adminSetRoles(tenant, target.getPublicId(), SystemRoles.TENANT_VIEWER).andReturn().getResponse().getStatus();
			case DEACTIVATE -> adminUserOp(tenant, target.getPublicId(), "deactivate").andReturn().getResponse().getStatus();
			case BLOCK -> adminUserOp(tenant, target.getPublicId(), "block").andReturn().getResponse().getStatus();
		};
	}

	private long activeOwners(Tenant tenant) {
		return sql.queryForObject("select count(*) from user_roles ur join roles r on r.id = ur.role_id join users u on u.id = ur.user_id "
				+ "where r.public_id = ? and u.tenant_id = ? and u.is_active = true and u.is_blocked = false", Long.class,
				SystemRoles.TENANT_OWNER, tenant.getId());
	}

	@Test
	void twoSimultaneousReductionsOfTheTwoOwnersLetExactlyOneThrough() throws Exception {
		assertThat(admin()).isNotBlank(); // minted once, so the threads share one token
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			for (Kind first : Kind.values()) {
				for (Kind second : Kind.values()) {
					Tenant tenant = newTenant();
					tenants.add(tenant);
					User a = tenantUser(tenant, SystemRoles.TENANT_OWNER);
					User b = tenantUser(tenant, SystemRoles.TENANT_OWNER);
					users.add(a);
					users.add(b);
					CyclicBarrier barrier = new CyclicBarrier(2);
					Callable<Integer> ofA = () -> {
						barrier.await(10, TimeUnit.SECONDS);
						return perform(first, tenant, a);
					};
					Callable<Integer> ofB = () -> {
						barrier.await(10, TimeUnit.SECONDS);
						return perform(second, tenant, b);
					};
					Future<Integer> fa = pool.submit(ofA);
					Future<Integer> fb = pool.submit(ofB);
					List<Integer> codes = List.of(fa.get(60, TimeUnit.SECONDS), fb.get(60, TimeUnit.SECONDS));

					assertThat(codes).as(first + " of A and " + second + " of B").containsExactlyInAnyOrder(200, 409);
					assertThat(activeOwners(tenant)).as(first + " of A and " + second + " of B").isEqualTo(1);
				}
			}
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	void aTenantWithOneOwnerNeverReachesZeroUnderManyThreads() throws Exception {
		Tenant tenant = newTenant();
		tenants.add(tenant);
		User a = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		User b = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		users.add(a);
		users.add(b);
		ExecutorService pool = Executors.newFixedThreadPool(6);
		try {
			CyclicBarrier barrier = new CyclicBarrier(6);
			List<Future<Integer>> results = new ArrayList<>();
			Kind[] kinds = { Kind.DEMOTE, Kind.DEACTIVATE, Kind.BLOCK };
			for (int i = 0; i < 6; i++) {
				User target = i % 2 == 0 ? a : b;
				Kind kind = kinds[i % 3];
				results.add(pool.submit(() -> {
					barrier.await(10, TimeUnit.SECONDS);
					return perform(kind, tenant, target);
				}));
			}
			long ok = 0;
			for (Future<Integer> result : results) {
				int code = result.get(60, TimeUnit.SECONDS);
				assertThat(code).isIn(200, 409);
				if (code == 200) {
					ok++;
				}
			}
			assertThat(activeOwners(tenant)).isGreaterThanOrEqualTo(1);
			assertThat(ok).isGreaterThanOrEqualTo(1);
		}
		finally {
			pool.shutdownNow();
		}
	}

	// ---------------------------------------------------------------------------------------------- OWNER protection vs a concurrent grant

	/**
	 * Holds the target's row lock in one transaction, grants OWNER in it and commits only when released. A NON-owner's request
	 * on that user meanwhile must wait for the lock and then SEE the new OWNER role (403): the OWNER status is read under the
	 * same row lock, not before it. Deterministic: the order is forced by the open transaction, not by timing luck (the only
	 * wait is "the request is still blocked after 700 ms", which can only fail the test in the safe direction).
	 */
	private int requestWhileAGrantIsPending(User target, Tenant tenant, java.util.function.Function<Long, Integer> request) throws Exception {
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<?> grant = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
				tenantUsers.findByPublicIdForUpdate(target.getPublicId()).orElseThrow();
				roleAssignments.assignTenantUserRole(target.getId(), SystemRoles.TENANT_OWNER);
				locked.countDown();
				try {
					release.await(30, TimeUnit.SECONDS);
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}));
			assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
			Future<Integer> blocked = pool.submit(() -> request.apply(0L));
			Thread.sleep(700);
			assertThat(blocked.isDone()).as("the request must wait for the row lock of the target").isFalse();
			release.countDown();
			grant.get(30, TimeUnit.SECONDS);
			return blocked.get(30, TimeUnit.SECONDS);
		}
		finally {
			release.countDown();
			pool.shutdownNow();
		}
	}

	@Test
	void aNonOwnersChangeWaitsForAPendingOwnerGrantAndThenSeesTheOwnerAndIsRefused() throws Exception {
		Tenant tenant = newTenant();
		tenants.add(tenant);
		User owner = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		User admin = tenantUser(tenant, SystemRoles.TENANT_ADMIN);
		User target = tenantUser(tenant, SystemRoles.TENANT_VIEWER);
		users.addAll(List.of(owner, admin, target));
		String adminAuth = bearerOf(admin, tenant);

		int code = requestWhileAGrantIsPending(target, tenant, ignored -> {
			try {
				return send("POST", USERS + "/" + target.getPublicId() + "/deactivate", adminAuth, null).andReturn().getResponse().getStatus();
			}
			catch (Exception e) {
				throw new IllegalStateException(e);
			}
		});

		assertThat(code).isEqualTo(403);
		assertThat(activeAndNotBlocked(target.getId())).isTrue();
	}

	@Test
	void aNonOwnersRolePutWaitsForAPendingOwnerGrantAndThenSeesTheOwnerAndIsRefused() throws Exception {
		Tenant tenant = newTenant();
		tenants.add(tenant);
		User owner = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		Role roleManager = roleService.createCustomRole(PermissionScope.TENANT, tenant.getId(), "rm-" + UUID.randomUUID(), null,
				Set.of("roles:write", "users:read", "users:write"));
		customRoles.add(roleManager);
		User manager = tenantUser(tenant, roleManager.publicId());
		User target = tenantUser(tenant, SystemRoles.TENANT_VIEWER);
		users.addAll(List.of(owner, manager, target));
		String managerAuth = bearerOf(manager, tenant);

		int code = requestWhileAGrantIsPending(target, tenant, ignored -> {
			try {
				return send("PUT", USERS + "/" + target.getPublicId() + "/roles", managerAuth, roleIds(SystemRoles.TENANT_VIEWER))
						.andReturn().getResponse().getStatus();
			}
			catch (Exception e) {
				throw new IllegalStateException(e);
			}
		});

		assertThat(code).isEqualTo(403);
		assertThat(holdsOwner(target.getId())).isTrue();
	}
}
