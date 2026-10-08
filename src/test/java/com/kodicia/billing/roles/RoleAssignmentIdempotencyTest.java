package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.repository.PermissionRepository;
import com.kodicia.billing.roles.repository.RoleRepository;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.users.domain.User;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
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
 * Grants and assignments are idempotent INSIDE a transaction without relying on a unique violation (T40b2): several real
 * threads, each in its own transaction, run the SAME assignment from a barrier and then keep using their transaction. On
 * PostgreSQL a failed duplicate insert would abort the transaction ("current transaction is aborted"), so the follow-up
 * statement and the commit prove none happens; exactly one thread adds the row, the others report "already there".
 * H2 here, PostgreSQL in the Pg subclass; committed data, removed afterwards.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class RoleAssignmentIdempotencyTest extends RolesApiSupport {

	private static final int THREADS = 8;

	@Autowired
	PlatformTransactionManager transactionManager;
	@Autowired
	RoleRepository roleRepository;
	@Autowired
	PermissionRepository permissionRepository;

	private final List<PlatformUser> platform = new ArrayList<>();
	private final List<Tenant> tenantsCreated = new ArrayList<>();
	private final List<Long> userIds = new ArrayList<>();
	private final List<UUID> roleIds = new ArrayList<>();

	@AfterEach
	void cleanUp() {
		for (PlatformUser user : platform) {
			jdbc.update("delete from admin_audit_log where platform_user_id = ?", user.getId());
			jdbc.update("delete from platform_user_roles where platform_user_id = ?", user.getId());
		}
		for (Long id : userIds) {
			jdbc.update("delete from user_roles where user_id = ?", id);
		}
		for (UUID role : roleIds) {
			jdbc.update("delete from roles where public_id = ?", role);
		}
		for (Long id : userIds) {
			jdbc.update("delete from users where id = ?", id);
		}
		for (PlatformUser user : platform) {
			jdbc.update("delete from platform_users where id = ?", user.getId());
		}
		for (Tenant tenant : tenantsCreated) {
			jdbc.update("delete from tenants where id = ?", tenant.getId());
		}
	}

	private List<Boolean> race(Callable<Boolean> inTransaction) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(THREADS);
		try {
			CyclicBarrier barrier = new CyclicBarrier(THREADS);
			List<Future<Boolean>> futures = new ArrayList<>();
			for (int i = 0; i < THREADS; i++) {
				futures.add(pool.submit(() -> {
					barrier.await(10, TimeUnit.SECONDS);
					return new TransactionTemplate(transactionManager).execute(status -> {
						try {
							boolean added = inTransaction.call();
							// the transaction is still usable after the statement (PostgreSQL would refuse after a failed insert)
							assertThat(jdbc.queryForObject("select count(*) from roles", Long.class)).isPositive();
							return added;
						}
						catch (RuntimeException e) {
							throw e;
						}
						catch (Exception e) {
							throw new IllegalStateException(e);
						}
					});
				}));
			}
			List<Boolean> results = new ArrayList<>();
			for (Future<Boolean> future : futures) {
				results.add(future.get(60, TimeUnit.SECONDS));
			}
			return results;
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	void identicalPlatformAssignmentsFromManyTransactionsAddOneRowAndAbortNone() throws Exception {
		PlatformUser user = newUser();
		platform.add(user);

		List<Boolean> results = race(() -> assignments.assignPlatformRole(user.getId(), SystemRoles.PLATFORM_SUPPORT));

		assertThat(results.stream().filter(r -> r).count()).as("exactly one thread added it").isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from platform_user_roles where platform_user_id = ?", Long.class,
				user.getId())).isEqualTo(1);
	}

	@Test
	void identicalTenantUserAssignmentsFromManyTransactionsAddOneRowAndAbortNone() throws Exception {
		Tenant tenant = newTenant();
		tenantsCreated.add(tenant);
		User user = newTenantUser(tenant);
		userIds.add(user.getId());

		List<Boolean> results = race(() -> assignments.assignTenantUserRole(user.getId(), SystemRoles.TENANT_ADMIN));

		assertThat(results.stream().filter(r -> r).count()).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from user_roles where user_id = ?", Long.class, user.getId()))
				.isEqualTo(1);
	}

	@Test
	void identicalPermissionGrantsFromManyTransactionsAddOneLinkAndAbortNone() throws Exception {
		Role role = roleService.createCustomRole(PermissionScope.PLATFORM, null, "idem-" + UUID.randomUUID(), null, Set.of());
		roleIds.add(role.publicId());
		long permission = permissionRepository.findByScopeAndCodes(PermissionScope.PLATFORM, Set.of("audit:read")).get(0).id();

		List<Boolean> results = race(() -> roleRepository.grant(role.id(), permission));

		assertThat(results.stream().filter(r -> r).count()).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from role_permissions where role_id = ?", Long.class, role.id()))
				.isEqualTo(1);
	}

	@Test
	void theApiUseCaseIsIdempotentToo() throws Exception {
		PlatformUser actor = newUser();
		PlatformUser target = newUser();
		platform.add(actor);
		platform.add(target);
		List<Boolean> results = race(() -> {
			var roles = userRolesService().replacePlatformUserRoles(actor.getPublicId(), target.getPublicId(),
					List.of(SystemRoles.PLATFORM_FINANCE));
			return roles.size() == 1;
		});
		assertThat(results).containsOnly(true);
		assertThat(jdbc.queryForObject("select count(*) from platform_user_roles where platform_user_id = ?", Long.class,
				target.getId())).isEqualTo(1);
		// one ROLE_ASSIGN row per row really added: exactly one in total
		assertThat(jdbc.queryForObject("select count(*) from admin_audit_log where action = 'ROLE_ASSIGN' and "
				+ "target_public_id = ?", Long.class, target.getPublicId())).isEqualTo(1);
	}

	@Autowired
	com.kodicia.billing.roles.service.UserRoleAdminService userRoleAdminService;

	private com.kodicia.billing.roles.service.UserRoleAdminService userRolesService() {
		return userRoleAdminService;
	}
}
