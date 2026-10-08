package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.service.LastSuperAdminGuard;
import java.util.ArrayList;
import java.util.List;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The last ACTIVE SUPER_ADMIN rule under REAL concurrency (T40b2): two admins, simultaneous demotions, deactivations and
 * blocks in every combination, from real threads against committed data (H2 here, PostgreSQL in the Pg subclass).
 * Whatever the interleaving, EXACTLY ONE admin ends reduced and one stays: the other request answers 409 and writes
 * nothing, and there are never zero active holders. The lock timeout answers 503 and changes nothing; operations that cannot
 * reduce the set take no lock at all. Not transactional itself: the setup makes every other holder of the shared database
 * inactive and the clean-up restores them and removes what this test created. The requests come from an operator that is NOT
 * a SUPER_ADMIN, so the answers never depend on a caller losing its own permissions mid-flight.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class LastSuperAdminConcurrencyTest extends RolesApiSupport {

	private static final int TIMEOUT_MS = 300;

	@Autowired
	PlatformTransactionManager transactionManager;
	@Autowired
	LastSuperAdminGuard guard;

	private PlatformUser a;
	private PlatformUser b;
	private PlatformUser operatorUser;
	private String operator;
	private Role operatorRole;
	private List<Long> previouslyActive = new ArrayList<>();
	private final List<PlatformUser> created = new ArrayList<>();
	private Object originalTimeout;

	@BeforeEach
	void setUp() {
		previouslyActive = jdbc.queryForList("select pu.id from platform_users pu where pu.is_active = true and pu.id in "
				+ "(select ur.platform_user_id from platform_user_roles ur join roles r on r.id = ur.role_id "
				+ "where r.public_id = ?)", Long.class, SystemRoles.PLATFORM_SUPER_ADMIN);
		jdbc.update("update platform_users set is_active = false where id in (select ur.platform_user_id from "
				+ "platform_user_roles ur join roles r on r.id = ur.role_id where r.public_id = ?)",
				SystemRoles.PLATFORM_SUPER_ADMIN);
		a = track(newUser(SystemRoles.PLATFORM_SUPER_ADMIN));
		b = track(newUser(SystemRoles.PLATFORM_SUPER_ADMIN));
		operatorRole = roleService.createCustomRole(PermissionScope.PLATFORM, null, "conc-operator-" + UUID.randomUUID(), null,
				Set.of("platform-users:read", "platform-users:write"));
		operatorUser = track(newUser());
		assignments.assignPlatformRole(operatorUser.getId(), operatorRole.publicId());
		operator = bearer(operatorUser);
		originalTimeout = ReflectionTestUtils.getField(guard, "timeoutMillis");
	}

	private PlatformUser track(PlatformUser user) {
		created.add(user);
		return user;
	}

	@AfterEach
	void cleanUp() {
		ReflectionTestUtils.setField(guard, "timeoutMillis", originalTimeout);
		for (PlatformUser user : created) {
			jdbc.update("delete from admin_audit_log where platform_user_id = ?", user.getId());
			jdbc.update("delete from admin_audit_log where target_public_id = ?", user.getPublicId());
			jdbc.update("delete from platform_user_roles where platform_user_id = ?", user.getId());
		}
		jdbc.update("delete from roles where public_id = ?", operatorRole.publicId());
		for (PlatformUser user : created) {
			jdbc.update("delete from platform_users where id = ?", user.getId());
		}
		for (Long id : previouslyActive) {
			jdbc.update("update platform_users set is_active = true where id = ?", id);
		}
	}

	// ---------------------------------------------------------------------------------------------- the operations

	private enum Kind {
		DEMOTE, DEACTIVATE, BLOCK
	}

	private int perform(Kind kind, PlatformUser target) throws Exception {
		String base = PLATFORM_USERS + "/" + target.getPublicId();
		return switch (kind) {
			case DEMOTE -> statusOf(put(base + "/roles", operator, roleIds(SystemRoles.PLATFORM_READ_ONLY)));
			case DEACTIVATE -> statusOf(post(base + "/deactivate", operator, null));
			case BLOCK -> statusOf(post(base + "/block", operator, null));
		};
	}

	private long activeHolders() {
		return jdbc.queryForObject("select count(*) from platform_user_roles ur join roles r on r.id = ur.role_id "
				+ "join platform_users pu on pu.id = ur.platform_user_id where r.public_id = ? and pu.is_active = true "
				+ "and pu.is_blocked = false and pu.id in (?, ?)", Long.class, SystemRoles.PLATFORM_SUPER_ADMIN, a.getId(),
				b.getId());
	}

	private long activeHoldersAnywhere() {
		return jdbc.queryForObject("select count(*) from platform_user_roles ur join roles r on r.id = ur.role_id "
				+ "join platform_users pu on pu.id = ur.platform_user_id where r.public_id = ? and pu.is_active = true "
				+ "and pu.is_blocked = false", Long.class, SystemRoles.PLATFORM_SUPER_ADMIN);
	}

	private long reducingAuditRows() {
		return jdbc.queryForObject("select count(*) from admin_audit_log where platform_user_id = ? and action = 'ROLE_UNASSIGN'",
				Long.class, operatorUser.getId());
	}

	private List<Integer> race(List<Callable<Integer>> tasks) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
		try {
			CyclicBarrier barrier = new CyclicBarrier(tasks.size());
			List<Future<Integer>> futures = new ArrayList<>();
			for (Callable<Integer> task : tasks) {
				futures.add(pool.submit(() -> {
					barrier.await(10, TimeUnit.SECONDS);
					return task.call();
				}));
			}
			List<Integer> statuses = new ArrayList<>();
			for (Future<Integer> future : futures) {
				statuses.add(future.get(60, TimeUnit.SECONDS));
			}
			return statuses;
		}
		finally {
			pool.shutdownNow();
		}
	}

	private void restoreBoth() {
		jdbc.update("update platform_users set is_active = true, is_blocked = false where id in (?, ?)", a.getId(), b.getId());
		for (PlatformUser user : List.of(a, b)) {
			assignments.assignPlatformRole(user.getId(), SystemRoles.PLATFORM_SUPER_ADMIN);
			assignments.unassignPlatformRole(user.getId(), SystemRoles.PLATFORM_READ_ONLY);
		}
	}

	// ---------------------------------------------------------------------------------------------- never zero

	@Test
	void everyCombinationOfSimultaneousDemoteDeactivateAndBlockOfTheLastTwoLeavesExactlyOneHolder() throws Exception {
		for (Kind first : Kind.values()) {
			for (Kind second : Kind.values()) {
				restoreBoth();
				assertThat(activeHolders()).isEqualTo(2);
				long rowsBefore = reducingAuditRows();

				List<Integer> statuses = race(List.of(() -> perform(first, a), () -> perform(second, b)));

				String label = first + " on A and " + second + " on B: " + statuses;
				assertThat(statuses).as(label).containsExactlyInAnyOrder(200, 409);
				assertThat(activeHolders()).as(label + " never zero, never two").isEqualTo(1);
				assertThat(activeHoldersAnywhere()).as(label).isEqualTo(1);
				long reducingRows = reducingAuditRows() - rowsBefore;
				long expectedRows = (statuses.get(0) == 200 ? first : second) == Kind.DEMOTE ? 1 : 0;
				assertThat(reducingRows).as(label + " the loser wrote no audit row").isEqualTo(expectedRows);
			}
		}
	}

	@Test
	void fourThreadsTwoPerAdminStillLeaveExactlyOneHolderAndIdempotentRepeatsAreAccepted() throws Exception {
		for (Kind first : Kind.values()) {
			for (Kind second : Kind.values()) {
				restoreBoth();
				List<Integer> statuses = race(List.of(() -> perform(first, a), () -> perform(first, a),
						() -> perform(second, b), () -> perform(second, b)));
				String label = first + " on A, " + second + " on B: " + statuses;
				// the admin that was reduced: both its requests are fine (the second is an idempotent repeat); the other: both 409
				assertThat(statuses.subList(0, 2)).as(label).containsOnly(statuses.get(0)).hasSize(2);
				assertThat(statuses.subList(2, 4)).as(label).containsOnly(statuses.get(2)).hasSize(2);
				assertThat(List.of(statuses.get(0), statuses.get(2))).as(label).containsExactlyInAnyOrder(200, 409);
				assertThat(activeHolders()).as(label).isEqualTo(1);
			}
		}
	}

	@Test
	void sameAdminDemotedTwiceAtOnceIsFineWhileTheOtherRemains() throws Exception {
		restoreBoth();
		List<Integer> statuses = race(List.of(() -> perform(Kind.DEMOTE, a), () -> perform(Kind.DEACTIVATE, a),
				() -> perform(Kind.BLOCK, a)));
		assertThat(statuses).containsOnly(200);
		assertThat(activeHolders()).isEqualTo(1);
	}

	@Test
	void twoAdminsWithManyThreadsAndMixedOperationsNeverEndAtZero() throws Exception {
		for (int round = 0; round < 3; round++) {
			restoreBoth();
			List<Callable<Integer>> tasks = new ArrayList<>();
			for (int i = 0; i < 3; i++) {
				tasks.add(() -> perform(Kind.DEMOTE, a));
				tasks.add(() -> perform(Kind.DEACTIVATE, b));
				tasks.add(() -> perform(Kind.BLOCK, a));
				tasks.add(() -> perform(Kind.DEMOTE, b));
			}
			List<Integer> statuses = race(tasks);
			assertThat(statuses).as("round " + round).containsOnly(200, 409);
			assertThat(activeHolders()).as("round " + round).isEqualTo(1);
		}
	}

	// ---------------------------------------------------------------------------------------------- the lock

	private interface Held {
		void run() throws Exception;
	}

	/** Holds the row lock of the SUPER_ADMIN role in another transaction while {@code body} runs. */
	private void whileTheSuperAdminRowIsLocked(Held body) throws Exception {
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		Future<?> holder = pool.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(s -> {
			jdbc.queryForList("select id from roles where public_id = ? for update", SystemRoles.PLATFORM_SUPER_ADMIN);
			locked.countDown();
			try {
				release.await(30, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}));
		try {
			assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
			body.run();
		}
		finally {
			release.countDown();
			holder.get(10, TimeUnit.SECONDS);
			pool.shutdown();
		}
	}

	@Test
	void aRequestThatCannotTakeTheLockInTimeAnswers503ChangesNothingAndSucceedsAfterwards() throws Exception {
		ReflectionTestUtils.setField(guard, "timeoutMillis", TIMEOUT_MS);
		String base = PLATFORM_USERS + "/" + a.getPublicId();
		long rows = auditRows();

		whileTheSuperAdminRowIsLocked(() -> {
			long started = System.nanoTime();
			post(base + "/deactivate", operator, null).andExpect(status().isServiceUnavailable())
					.andExpect(jsonPath("$.detail").exists());
			assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).as("bounded wait").isLessThan(8000);
			post(base + "/block", operator, null).andExpect(status().isServiceUnavailable());
			put(base + "/roles", operator, roleIds(SystemRoles.PLATFORM_READ_ONLY)).andExpect(status().isServiceUnavailable());
		});

		assertThat(activeHolders()).isEqualTo(2);
		assertThat(auditRows()).isEqualTo(rows);
		post(base + "/deactivate", operator, null).andExpect(status().isOk());
		restoreBoth();
	}

	@Test
	void operationsThatCannotReduceTheSetTakeNoLockAndAreNotBlockedByIt() throws Exception {
		ReflectionTestUtils.setField(guard, "timeoutMillis", TIMEOUT_MS);
		PlatformUser support = track(newUser(SystemRoles.PLATFORM_SUPPORT));
		PlatformUser plain = track(newUser());

		whileTheSuperAdminRowIsLocked(() -> {
			// a user that is not a SUPER_ADMIN: never needs the lock or the count
			perform(Kind.DEMOTE, support);
			assertThat(perform(Kind.DEACTIVATE, support)).isEqualTo(200);
			assertThat(perform(Kind.BLOCK, plain)).isEqualTo(200);
			assertThat(perform(Kind.DEMOTE, plain)).isEqualTo(200);
			// re-assigning the same set (SUPER_ADMIN kept) is a no-op without the lock
			put(PLATFORM_USERS + "/" + a.getPublicId() + "/roles", operator, roleIds(SystemRoles.PLATFORM_SUPER_ADMIN))
					.andExpect(status().isOk());
			// activation, unblocking and giving more roles never reduce the set
			post(PLATFORM_USERS + "/" + a.getPublicId() + "/activate", operator, null).andExpect(status().isOk());
			post(PLATFORM_USERS + "/" + a.getPublicId() + "/unblock", operator, null).andExpect(status().isOk());
			put(PLATFORM_USERS + "/" + a.getPublicId() + "/roles", operator,
					roleIds(SystemRoles.PLATFORM_SUPER_ADMIN, SystemRoles.PLATFORM_SUPPORT)).andExpect(status().isOk());
		});
		assertThat(activeHolders()).isEqualTo(2);
	}
}
