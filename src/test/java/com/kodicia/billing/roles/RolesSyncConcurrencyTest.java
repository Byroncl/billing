package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.PermissionDef;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.SystemRoleDef;
import com.kodicia.billing.transactions.TransactionsTestSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Several instances starting at once: two real threads run the sync on a catalog that has a NEW permission and a NEW
 * system role, from a barrier, against committed data. Nothing is duplicated, nobody fails, a lost race is harmless.
 * Not transactional (the threads need real commits); it removes every row it created. Reuses the
 * {@link TransactionsTestSupport} context (no new Spring context); PostgreSQL runs it through the Pg subclass.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class RolesSyncConcurrencyTest extends TransactionsTestSupport {

	private static final UUID EXTRA_ROLE = UUID.fromString("00000000-0000-4000-8000-00000000a0fe");

	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	PermissionCatalogSync sync;
	@Autowired
	PermissionCatalog catalog;

	private PermissionCatalog extended() {
		List<SystemRoleDef> defs = new ArrayList<>(catalog.systemRoles());
		defs.add(new SystemRoleDef(PermissionScope.PLATFORM, "ZZ_CONCURRENT", EXTRA_ROLE, "Concurrency test role.", p -> true));
		return catalog.with(new PermissionDef(PermissionScope.PLATFORM, "zz-race:read", "Race test read."))
				.with(new PermissionDef(PermissionScope.TENANT, "zz-race:read", "Race test read for tenants."))
				.withSystemRoles(defs);
	}

	private void cleanUp() {
		jdbc.update("delete from role_permissions where role_id in (select id from roles where public_id = ?)", EXTRA_ROLE);
		jdbc.update("delete from role_permissions where permission_id in (select id from permissions where code = 'zz-race:read')");
		jdbc.update("delete from roles where public_id = ?", EXTRA_ROLE);
		jdbc.update("delete from permissions where code = 'zz-race:read'");
	}

	private PermissionCatalogSync.Result[] runConcurrently(PermissionCatalog target, int threads) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			CyclicBarrier barrier = new CyclicBarrier(threads);
			List<Future<PermissionCatalogSync.Result>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				Callable<PermissionCatalogSync.Result> task = () -> {
					barrier.await(10, TimeUnit.SECONDS);
					return sync.sync(target);
				};
				futures.add(pool.submit(task));
			}
			PermissionCatalogSync.Result[] results = new PermissionCatalogSync.Result[threads];
			for (int i = 0; i < threads; i++) {
				results[i] = futures.get(i).get(60, TimeUnit.SECONDS);
			}
			return results;
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	void twoInstancesSyncingAtTheSameTimeCreateEverythingExactlyOnce() throws Exception {
		cleanUp();
		try {
			PermissionCatalog target = extended();
			for (int round = 0; round < 3; round++) {
				cleanUp();
				PermissionCatalogSync.Result[] results = runConcurrently(target, 2);

				// exactly one permission per scope, one role row, one grant of the new code per matching system role
				assertThat(jdbc.queryForObject("select count(*) from permissions where code = 'zz-race:read'", Long.class))
						.as("round %d", round).isEqualTo(2L);
				assertThat(jdbc.queryForObject("select count(*) from roles where public_id = ?", Long.class, EXTRA_ROLE))
						.isOne();
				assertThat(results[0].permissionsCreated() + results[1].permissionsCreated()).as("created exactly once")
						.isEqualTo(2);
				assertThat(results[0].rolesCreated() + results[1].rolesCreated()).isOne();
				assertThat(jdbc.queryForObject("select count(*) from role_permissions rp join permissions p on p.id = "
						+ "rp.permission_id where p.code = 'zz-race:read' and p.scope = 'PLATFORM'", Long.class))
						.as("SUPER_ADMIN, SUPPORT, READ_ONLY and the extra role").isEqualTo(4L);
				assertThat(jdbc.queryForObject("select count(*) from role_permissions rp join permissions p on p.id = "
						+ "rp.permission_id where p.code = 'zz-race:read' and p.scope = 'TENANT'", Long.class))
						.as("OWNER, ADMIN and VIEWER").isEqualTo(3L);
				assertThat(sync.sync(target).changes()).as("a later run finds nothing to do").isZero();
			}
			// the default catalog is untouched by the extra rows: restoring it only deactivates the extra code
			assertThat(sync.sync(catalog).permissionsDeactivated()).isEqualTo(2);
		}
		finally {
			cleanUp();
			assertThat(sync.sync(catalog).changes()).as("the committed catalog is back to the code's").isZero();
		}
	}

	@Test
	void fourInstancesAtOnceAlsoEndConsistent() throws Exception {
		cleanUp();
		try {
			PermissionCatalog target = extended();
			PermissionCatalogSync.Result[] results = runConcurrently(target, 4);
			int created = 0;
			for (PermissionCatalogSync.Result result : results) {
				created += result.permissionsCreated();
			}
			assertThat(created).isEqualTo(2);
			assertThat(jdbc.queryForObject("select count(*) from permissions where code = 'zz-race:read'", Long.class))
					.isEqualTo(2L);
			assertThat(jdbc.queryForObject("select count(*) from roles where public_id = ?", Long.class, EXTRA_ROLE)).isOne();
		}
		finally {
			cleanUp();
		}
	}
}
