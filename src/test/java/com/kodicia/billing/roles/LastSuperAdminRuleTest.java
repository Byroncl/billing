package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The last ACTIVE SUPER_ADMIN rule (T40b2), sequentially on the real stack (the concurrent behaviour has its own test).
 * The shared database may hold other active SUPER_ADMIN users committed by other tests, so every test first makes the
 * holders it does not use inactive INSIDE its own transaction (rolled back at the end): the rule is then exercised with
 * exactly one or two holders. An operator user with {@code platform-users:write} (and no SUPER_ADMIN) performs the
 * changes, so the answers never depend on the target also being the caller; the self cases use the caller's own token.
 */
public class LastSuperAdminRuleTest extends RolesApiSupport {

	private static final String LAST = "The last active SUPER_ADMIN cannot lose the role, be deactivated or be blocked.";

	@Autowired
	EntityManager em;

	private PlatformUser a;
	private PlatformUser b;
	private String operator;

	@BeforeEach
	void admins() {
		a = newUser(SystemRoles.PLATFORM_SUPER_ADMIN);
		b = newUser(SystemRoles.PLATFORM_SUPER_ADMIN);
		Role manager = customPlatformRole("operator", "platform-users:read", "platform-users:write", "roles:read", "roles:write");
		PlatformUser op = newUser();
		assignments.assignPlatformRole(op.getId(), manager.publicId());
		operator = bearer(op);
	}

	/** Only the given users stay active SUPER_ADMIN holders (the others are made inactive in this transaction). */
	private void onlyHolders(PlatformUser... keep) {
		em.flush();
		List<Object> args = new ArrayList<>();
		args.add(SystemRoles.PLATFORM_SUPER_ADMIN);
		StringBuilder in = new StringBuilder();
		for (PlatformUser user : keep) {
			in.append(in.length() == 0 ? "?" : ", ?");
			args.add(user.getId());
		}
		jdbc.update("update platform_users set is_active = false where id in (select ur.platform_user_id from "
				+ "platform_user_roles ur join roles r on r.id = ur.role_id where r.public_id = ?) and id not in (" + in + ")",
				args.toArray());
		em.clear();
		a = platformUsers.findById(a.getId()).orElseThrow();
		b = platformUsers.findById(b.getId()).orElseThrow();
	}

	private long activeHolders() {
		em.flush();
		return jdbc.queryForObject("select count(*) from platform_user_roles ur join roles r on r.id = ur.role_id "
				+ "join platform_users pu on pu.id = ur.platform_user_id where r.public_id = ? and pu.is_active = true "
				+ "and pu.is_blocked = false", Long.class, SystemRoles.PLATFORM_SUPER_ADMIN);
	}

	private boolean holds(PlatformUser user) {
		return jdbc.queryForObject("select count(*) from platform_user_roles ur join roles r on r.id = ur.role_id "
				+ "where r.public_id = ? and ur.platform_user_id = ?", Long.class, SystemRoles.PLATFORM_SUPER_ADMIN, user.getId()) > 0;
	}

	private ResultActions demote(String actor, PlatformUser target) throws Exception {
		return put(PLATFORM_USERS + "/" + target.getPublicId() + "/roles", actor, roleIds(SystemRoles.PLATFORM_READ_ONLY));
	}

	private ResultActions deactivate(String actor, PlatformUser target) throws Exception {
		return post(PLATFORM_USERS + "/" + target.getPublicId() + "/deactivate", actor, null);
	}

	private ResultActions block(String actor, PlatformUser target) throws Exception {
		return post(PLATFORM_USERS + "/" + target.getPublicId() + "/block", actor, null);
	}

	private void assertProtected(String actor, PlatformUser target) throws Exception {
		long before = auditRows();
		demote(actor, target).andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value(LAST));
		put(PLATFORM_USERS + "/" + target.getPublicId() + "/roles", actor, "{\"roleIds\":[]}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value(LAST));
		deactivate(actor, target).andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value(LAST));
		block(actor, target).andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value(LAST));
		assertThat(holds(target)).isTrue();
		PlatformUser reloaded = platformUsers.findByPublicId(target.getPublicId()).orElseThrow();
		assertThat(reloaded.isActive()).isTrue();
		assertThat(reloaded.isBlocked()).isFalse();
		assertThat(auditRows()).as("a refused change writes no audit row").isEqualTo(before);
	}

	// ---------------------------------------------------------------------------------------------- one holder

	@Test
	void theOnlyActiveSuperAdminCannotBeDemotedDeactivatedOrBlockedByAnyone() throws Exception {
		onlyHolders(a);
		assertThat(activeHolders()).isEqualTo(1);

		assertProtected(operator, a);
		// ... including by itself: the old self rule is replaced, the answer for the last holder is the same 409
		assertProtected(bearer(a), a);
		assertThat(activeHolders()).isEqualTo(1);
	}

	@Test
	void theLastHolderMayStillKeepOrExtendItsRolesAndReadItself() throws Exception {
		onlyHolders(a);
		String self = bearer(a);
		String uri = PLATFORM_USERS + "/" + a.getPublicId() + "/roles";

		put(uri, self, roleIds(SystemRoles.PLATFORM_SUPER_ADMIN, SystemRoles.PLATFORM_SUPPORT)).andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2));
		put(uri, self, roleIds(SystemRoles.PLATFORM_SUPER_ADMIN)).andExpect(status().isOk());
		put(uri, self, roleIds(SystemRoles.PLATFORM_SUPER_ADMIN)).andExpect(status().isOk()); // same set again: a no-op
		post(PLATFORM_USERS + "/" + a.getPublicId() + "/activate", self, null).andExpect(status().isOk());
		post(PLATFORM_USERS + "/" + a.getPublicId() + "/unblock", self, null).andExpect(status().isOk());
		patch(PLATFORM_USERS + "/" + a.getPublicId(), self, "{\"firstName\":\"Self\"}").andExpect(status().isOk());
		assertThat(holds(a)).isTrue();
	}

	@Test
	void usersWhoAreNotSuperAdminsCanAlwaysBeDemotedDeactivatedAndBlocked() throws Exception {
		onlyHolders(a);
		PlatformUser support = newUser(SystemRoles.PLATFORM_SUPPORT);
		PlatformUser plain = newUser();

		demote(operator, support).andExpect(status().isOk());
		deactivate(operator, support).andExpect(status().isOk());
		block(operator, support).andExpect(status().isOk());
		put(PLATFORM_USERS + "/" + plain.getPublicId() + "/roles", operator, roleIds(SystemRoles.PLATFORM_FINANCE))
				.andExpect(status().isOk());
		deactivate(operator, plain).andExpect(status().isOk());
		block(operator, plain).andExpect(status().isOk());
		assertThat(activeHolders()).isEqualTo(1);
	}

	@Test
	void anInactiveOrBlockedHolderIsNotCounted() throws Exception {
		onlyHolders(a, b);
		// b is inactive: a is the only ACTIVE holder, so a is protected even though two users hold the role
		deactivate(operator, b).andExpect(status().isOk());
		assertThat(activeHolders()).isEqualTo(1);
		assertProtected(operator, a);

		// the inactive holder can lose the role: it never counted, so the active set does not shrink
		demote(operator, b).andExpect(status().isOk());
		assertThat(holds(b)).isFalse();
		assertProtected(operator, a);

		// reactivating b (it no longer holds the role) does not change the protection of a
		post(PLATFORM_USERS + "/" + b.getPublicId() + "/activate", operator, null).andExpect(status().isOk());
		assertProtected(operator, a);
	}

	@Test
	void aBlockedSecondHolderDoesNotCountEitherAndUnblockingItLiftsTheProtection() throws Exception {
		onlyHolders(a, b);
		block(operator, b).andExpect(status().isOk());
		assertProtected(operator, a);
		post(PLATFORM_USERS + "/" + b.getPublicId() + "/unblock", operator, null).andExpect(status().isOk());
		assertThat(activeHolders()).isEqualTo(2);
		block(operator, a).andExpect(status().isOk());
		assertProtected(operator, b);
	}

	// ---------------------------------------------------------------------------------------------- two holders

	@Test
	void withTwoHoldersOneCanBeDemotedAndTheNewLastOneIsProtectedAgain() throws Exception {
		onlyHolders(a, b);
		assertThat(activeHolders()).isEqualTo(2);

		demote(operator, a).andExpect(status().isOk());
		assertThat(holds(a)).isFalse();
		assertThat(activeHolders()).isEqualTo(1);
		assertProtected(operator, b);
		assertProtected(bearer(b), b);
	}

	@Test
	void withTwoHoldersOneCanBeDeactivatedAndTheNewLastOneIsProtectedAgain() throws Exception {
		onlyHolders(a, b);
		deactivate(operator, a).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
		assertProtected(operator, b);
	}

	@Test
	void withTwoHoldersOneCanBeBlockedAndTheNewLastOneIsProtectedAgain() throws Exception {
		onlyHolders(a, b);
		block(operator, a).andExpect(status().isOk()).andExpect(jsonPath("$.blocked").value(true));
		assertProtected(operator, b);
	}

	@Test
	void selfDeactivationAndSelfDemotionAreAllowedWhenAnotherActiveSuperAdminExists() throws Exception {
		onlyHolders(a, b);
		// the old rule refused any self deactivation or block; now it only matters whether a holder remains
		deactivate(bearer(a), a).andExpect(status().isOk());
		assertThat(activeHolders()).isEqualTo(1);
		assertProtected(bearer(b), b);

		post(PLATFORM_USERS + "/" + a.getPublicId() + "/activate", bearer(b), null).andExpect(status().isOk());
		block(bearer(a), a).andExpect(status().isOk());
		post(PLATFORM_USERS + "/" + a.getPublicId() + "/unblock", bearer(b), null).andExpect(status().isOk());
		demote(bearer(a), a).andExpect(status().isOk());
		assertProtected(bearer(b), b);
	}

	@Test
	void removingTheRoleBySettingAnotherSetCountsAsLosingItEvenWhenOtherRolesAreAdded() throws Exception {
		onlyHolders(a);
		put(PLATFORM_USERS + "/" + a.getPublicId() + "/roles", operator,
				roleIds(SystemRoles.PLATFORM_FINANCE, SystemRoles.PLATFORM_SUPPORT, SystemRoles.PLATFORM_READ_ONLY))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value(LAST));
		assertThat(assignments.rolesOfPlatformUser(a.getId())).extracting(Role::publicId)
				.containsExactly(SystemRoles.PLATFORM_SUPER_ADMIN);
	}

	@Test
	void anotherUserGainingSuperAdminLiftsTheProtectionOfTheFirst() throws Exception {
		onlyHolders(a);
		PlatformUser c = newUser();
		assertProtected(operator, a);
		put(PLATFORM_USERS + "/" + c.getPublicId() + "/roles", operator, roleIds(SystemRoles.PLATFORM_SUPER_ADMIN))
				.andExpect(status().isOk());
		assertThat(activeHolders()).isEqualTo(2);
		demote(operator, a).andExpect(status().isOk());
		assertProtected(operator, c);
	}

	@Test
	void theSelfLockoutGuardIsGoneAndTheUnknownUserStays404() throws Exception {
		onlyHolders(a, b);
		// the pre-T40b2 guard compared the URL spelling of the caller's id; nothing of that is left
		deactivate(bearer(a), a).andExpect(status().isOk());
		deactivate(operator, newUser()).andExpect(status().isOk());
		post(PLATFORM_USERS + "/" + UUID.randomUUID() + "/deactivate", operator, null).andExpect(status().isNotFound());
		post(PLATFORM_USERS + "/" + UUID.randomUUID() + "/block", operator, null).andExpect(status().isNotFound());
		boolean exists;
		try {
			Class.forName("com.kodicia.billing.platform.domain.SelfLockoutException");
			exists = true;
		}
		catch (ClassNotFoundException e) {
			exists = false;
		}
		assertThat(exists).as("SelfLockoutException was removed").isFalse();
	}
}
