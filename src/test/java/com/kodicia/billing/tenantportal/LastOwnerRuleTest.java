package com.kodicia.billing.tenantportal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.users.domain.User;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * The last-OWNER rule of a tenant (tenant-portal-v1 T2), the tenant twin of the last SUPER_ADMIN rule: the last ACTIVE (active
 * and not blocked) OWNER of a tenant cannot lose the role, be deactivated or be blocked, by anyone including itself, through the
 * staff API and through the portal alike. It is PER TENANT: another tenant's owners never count, and a tenant that has no OWNER
 * at all is not constrained. H2 here, PostgreSQL in the Pg subclass; rolled back per test (the real threads are in
 * {@link LastOwnerConcurrencyTest}).
 */
public class LastOwnerRuleTest extends TenantUsersTestSupport {

	private static final String HOLDS_OWNER_ERROR = "$.detail";

	@Test
	void theLastOwnerCannotBeDemotedDeactivatedOrBlockedThroughTheStaffApi() throws Exception {
		Tenant tenant = newTenant();
		User owner = tenantUser(tenant, SystemRoles.TENANT_OWNER);

		adminSetRoles(tenant, owner.getPublicId()).andExpect(status().isConflict()).andExpect(jsonPath(HOLDS_OWNER_ERROR).value(LAST_OWNER));
		adminSetRoles(tenant, owner.getPublicId(), SystemRoles.TENANT_VIEWER).andExpect(status().isConflict())
				.andExpect(jsonPath(HOLDS_OWNER_ERROR).value(LAST_OWNER));
		adminUserOp(tenant, owner.getPublicId(), "deactivate").andExpect(status().isConflict())
				.andExpect(jsonPath(HOLDS_OWNER_ERROR).value(LAST_OWNER));
		adminUserOp(tenant, owner.getPublicId(), "block").andExpect(status().isConflict())
				.andExpect(jsonPath(HOLDS_OWNER_ERROR).value(LAST_OWNER));

		assertThat(holdsOwner(owner.getId())).isTrue();
		assertThat(activeAndNotBlocked(owner.getId())).isTrue();
	}

	@Test
	void theLastOwnerCannotLoseItselfThroughThePortalEither() throws Exception {
		Tenant tenant = newTenant();
		User owner = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		String auth = bearerOf(owner, tenant);
		String me = USERS + "/" + owner.getPublicId();

		send("PUT", me + "/roles", auth, roleIds()).andExpect(status().isConflict()).andExpect(jsonPath(HOLDS_OWNER_ERROR).value(LAST_OWNER));
		send("PUT", me + "/roles", auth, roleIds(SystemRoles.TENANT_ADMIN)).andExpect(status().isConflict());
		send("POST", me + "/deactivate", auth, null).andExpect(status().isConflict());
		send("POST", me + "/block", auth, null).andExpect(status().isConflict());

		assertThat(holdsOwner(owner.getId())).isTrue();
		assertThat(activeAndNotBlocked(owner.getId())).isTrue();
	}

	@Test
	void withASecondOwnerEitherCanGoButThenTheOtherBecomesTheLast() throws Exception {
		Tenant tenant = newTenant();
		User a = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		User b = tenantUser(tenant, SystemRoles.TENANT_OWNER);

		send("POST", USERS + "/" + b.getPublicId() + "/deactivate", bearerOf(a, tenant), null).andExpect(status().isOk())
				.andExpect(jsonPath("$.active").value(false));

		// b no longer counts: a is the last one now
		send("POST", USERS + "/" + a.getPublicId() + "/deactivate", bearerOf(a, tenant), null).andExpect(status().isConflict());
		adminSetRoles(tenant, a.getPublicId(), SystemRoles.TENANT_VIEWER).andExpect(status().isConflict());
		adminUserOp(tenant, a.getPublicId(), "block").andExpect(status().isConflict());
	}

	@Test
	void anOwnerMayDeactivateItselfWhileAnotherActiveOwnerExists() throws Exception {
		Tenant tenant = newTenant();
		User a = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		tenantUser(tenant, SystemRoles.TENANT_OWNER);

		send("POST", USERS + "/" + a.getPublicId() + "/deactivate", bearerOf(a, tenant), null).andExpect(status().isOk());
		assertThat(activeAndNotBlocked(a.getId())).isFalse();
	}

	@Test
	void anInactiveOrBlockedOwnerNeverCountsAsTheRemainingOne() throws Exception {
		Tenant tenant = newTenant();
		User active = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		User inactive = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		User blocked = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		adminUserOp(tenant, inactive.getPublicId(), "deactivate").andExpect(status().isOk());
		adminUserOp(tenant, blocked.getPublicId(), "block").andExpect(status().isOk());

		adminSetRoles(tenant, active.getPublicId()).andExpect(status().isConflict());
		// removing the role from a holder that is already out of the count is allowed
		adminSetRoles(tenant, inactive.getPublicId()).andExpect(status().isOk());
		adminSetRoles(tenant, blocked.getPublicId()).andExpect(status().isOk());
		assertThat(holdsOwner(inactive.getId())).isFalse();
		// and an owner that is out of the count can be deactivated or blocked again without the rule
		adminUserOp(tenant, active.getPublicId(), "deactivate").andExpect(status().isConflict());
	}

	@Test
	void theRuleIsPerTenantAndATenantWithoutAnOwnerIsNotConstrained() throws Exception {
		Tenant one = newTenant();
		Tenant two = newTenant();
		User soleOfOne = tenantUser(one, SystemRoles.TENANT_OWNER);
		tenantUser(two, SystemRoles.TENANT_OWNER);
		tenantUser(two, SystemRoles.TENANT_OWNER);
		User viewer = tenantUser(two, SystemRoles.TENANT_VIEWER);

		// the owners of the other tenant do not count for this one
		adminUserOp(one, soleOfOne.getPublicId(), "deactivate").andExpect(status().isConflict());
		// a tenant with no owner at all: nothing to protect
		adminUserOp(two, viewer.getPublicId(), "deactivate").andExpect(status().isOk());
		adminSetRoles(two, viewer.getPublicId(), SystemRoles.TENANT_ADMIN).andExpect(status().isOk());
		Tenant none = newTenant();
		User plain = tenantUser(none, SystemRoles.TENANT_ADMIN);
		adminUserOp(none, plain.getPublicId(), "block").andExpect(status().isOk());
	}

	@Test
	void anOwnerKeepingTheRoleIsNeverRefusedAndAddingOwnersIsAlwaysFine() throws Exception {
		Tenant tenant = newTenant();
		User owner = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		User admin = tenantUser(tenant, SystemRoles.TENANT_ADMIN);

		adminSetRoles(tenant, owner.getPublicId(), SystemRoles.TENANT_OWNER, SystemRoles.TENANT_FINANCE).andExpect(status().isOk());
		adminSetRoles(tenant, admin.getPublicId(), SystemRoles.TENANT_OWNER).andExpect(status().isOk());
		// now there are two: the first may be demoted
		adminSetRoles(tenant, owner.getPublicId(), SystemRoles.TENANT_VIEWER).andExpect(status().isOk());
		assertThat(List.of(holdsOwner(owner.getId()), holdsOwner(admin.getId()))).containsExactly(false, true);
		assertThat(HttpStatus.CONFLICT.value()).isEqualTo(409);
	}
}
