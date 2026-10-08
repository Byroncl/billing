package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.service.RoleAdminService;
import com.kodicia.billing.roles.service.UserRoleAdminService;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Same-transaction semantics of the audit rows, with REAL commits and rollbacks (T40b2): a role or assignment change and
 * its audit row commit together, and when the surrounding transaction fails AFTER the change neither the change nor the
 * row survives. Not transactional itself; it removes everything it created. H2 here, PostgreSQL in the Pg subclass.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class RoleAuditRollbackTest extends RolesApiSupport {

	@Autowired
	PlatformTransactionManager transactionManager;
	@Autowired
	RoleAdminService roleAdmin;
	@Autowired
	UserRoleAdminService userRoles;

	private final List<PlatformUser> users = new ArrayList<>();
	private final List<UUID> roles = new ArrayList<>();

	@AfterEach
	void cleanUp() {
		for (PlatformUser user : users) {
			jdbc.update("delete from admin_audit_log where platform_user_id = ?", user.getId());
			jdbc.update("delete from platform_user_roles where platform_user_id = ?", user.getId());
		}
		for (UUID role : roles) {
			jdbc.update("delete from admin_audit_log where target_public_id = ?", role);
			jdbc.update("delete from roles where public_id = ? and is_system = false", role);
		}
		for (PlatformUser user : users) {
			jdbc.update("delete from admin_audit_log where target_public_id = ?", user.getPublicId());
			jdbc.update("delete from platform_users where id = ?", user.getId());
		}
	}

	private PlatformUser committedUser(UUID... systemRoles) {
		PlatformUser user = newUser(systemRoles);
		users.add(user);
		return user;
	}

	private TransactionTemplate tx() {
		return new TransactionTemplate(transactionManager);
	}

	private long audit(PlatformUser actor) {
		return jdbc.queryForObject("select count(*) from admin_audit_log where platform_user_id = ?", Long.class, actor.getId());
	}

	private long rolesNamed(String name) {
		return jdbc.queryForObject("select count(*) from roles where name_key = lower(?)", Long.class, name);
	}

	private static final class Boom extends RuntimeException {
	}

	@Test
	void aCommittedChangeKeepsItsRowAndAFailureAfterTheChangeLeavesNeitherTheChangeNorTheRow() {
		PlatformUser actor = committedUser();
		String name = "audit-rollback-" + UUID.randomUUID();

		// create, then the transaction fails: no role, no row
		assertThatThrownBy(() -> tx().executeWithoutResult(s -> {
			roleAdmin.createRole(actor.getPublicId(), PermissionScope.PLATFORM, null, name, null, Set.of("audit:read"));
			assertThat(rolesNamed(name)).as("visible inside the transaction").isEqualTo(1);
			throw new Boom();
		})).isInstanceOf(Boom.class);
		assertThat(rolesNamed(name)).isZero();
		assertThat(audit(actor)).isZero();

		// create and commit: role and row exist together
		Role role = tx().execute(s -> roleAdmin.createRole(actor.getPublicId(), PermissionScope.PLATFORM, null, name, "d",
				Set.of("audit:read")).role());
		roles.add(role.publicId());
		assertThat(rolesNamed(name)).isEqualTo(1);
		assertThat(audit(actor)).isEqualTo(1);

		// update, then fail: the role is as before and there is no second row
		assertThatThrownBy(() -> tx().executeWithoutResult(s -> {
			roleAdmin.updateRole(actor.getPublicId(), role.publicId(), name + "-b", "e", Set.of("ops:read"));
			throw new Boom();
		})).isInstanceOf(Boom.class);
		assertThat(roleService.findByPublicId(role.publicId()).orElseThrow().name()).isEqualTo(name);
		assertThat(roleService.permissionCodes(role.publicId())).containsExactly("audit:read");
		assertThat(audit(actor)).isEqualTo(1);

		// delete, then fail: the role is still there
		assertThatThrownBy(() -> tx().executeWithoutResult(s -> {
			roleAdmin.deleteRole(actor.getPublicId(), role.publicId());
			throw new Boom();
		})).isInstanceOf(Boom.class);
		assertThat(rolesNamed(name)).isEqualTo(1);
		assertThat(audit(actor)).isEqualTo(1);

		// update and delete for real: two more rows, in order
		tx().executeWithoutResult(s -> roleAdmin.updateRole(actor.getPublicId(), role.publicId(), name + "-b", null, null));
		assertThat(audit(actor)).isEqualTo(2);
		tx().executeWithoutResult(s -> roleAdmin.deleteRole(actor.getPublicId(), role.publicId()));
		assertThat(audit(actor)).isEqualTo(3);
		assertThat(jdbc.queryForList("select action from admin_audit_log where platform_user_id = ? order by id", String.class,
				actor.getId())).containsExactly("ROLE_CREATE", "ROLE_UPDATE", "ROLE_DELETE");
	}

	@Test
	void anAssignmentChangeAndItsRowsRollBackTogether() {
		PlatformUser actor = committedUser();
		PlatformUser target = committedUser(SystemRoles.PLATFORM_READ_ONLY);

		assertThatThrownBy(() -> tx().executeWithoutResult(s -> {
			userRoles.replacePlatformUserRoles(actor.getPublicId(), target.getPublicId(), List.of(SystemRoles.PLATFORM_FINANCE));
			assertThat(assignments.rolesOfPlatformUser(target.getId())).extracting(Role::publicId)
					.containsExactly(SystemRoles.PLATFORM_FINANCE);
			throw new Boom();
		})).isInstanceOf(Boom.class);
		assertThat(assignments.rolesOfPlatformUser(target.getId())).extracting(Role::publicId)
				.containsExactly(SystemRoles.PLATFORM_READ_ONLY);
		assertThat(audit(actor)).isZero();

		tx().executeWithoutResult(s -> userRoles.replacePlatformUserRoles(actor.getPublicId(), target.getPublicId(),
				List.of(SystemRoles.PLATFORM_FINANCE)));
		assertThat(assignments.rolesOfPlatformUser(target.getId())).extracting(Role::publicId)
				.containsExactly(SystemRoles.PLATFORM_FINANCE);
		assertThat(audit(actor)).isEqualTo(2);
	}

	@Test
	void aRejectedRequestWritesNothingEvenWhenItIsCommittedForReal() throws Exception {
		PlatformUser actor = committedUser(SystemRoles.PLATFORM_SUPPORT);
		PlatformUser target = committedUser();
		Role custom = tx().execute(s -> roleService.createCustomRole(PermissionScope.PLATFORM, null,
				"rejected-" + UUID.randomUUID(), null, Set.of("platform-users:write", "platform-users:read", "roles:write")));
		roles.add(custom.publicId());
		assignments.assignPlatformRole(actor.getId(), custom.publicId());
		String auth = bearer(actor);
		String uri = PLATFORM_USERS + "/" + target.getPublicId() + "/roles";

		put(uri, auth, roleIds(UUID.randomUUID())).andExpect(status().isNotFound());
		put(uri, auth, roleIds(SystemRoles.TENANT_VIEWER)).andExpect(status().isUnprocessableEntity());
		delete("/api/v1/admin/roles/" + SystemRoles.PLATFORM_FINANCE, auth).andExpect(status().isConflict());
		patch("/api/v1/admin/roles/" + UUID.randomUUID(), auth, "{\"name\":\"x\"}").andExpect(status().isNotFound());
		post("/api/v1/admin/roles", auth, createRoleBody("PLATFORM", null, "bad", null, "webhooks:read"))
				.andExpect(status().isUnprocessableEntity());

		assertThat(audit(actor)).isZero();
		assertThat(assignments.rolesOfPlatformUser(target.getId())).isEmpty();
	}
}
