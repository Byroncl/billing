package com.kodicia.billing.auth;

import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.login.AuthenticatedPrincipal;
import com.kodicia.billing.login.LoginKind;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.service.RoleAssignmentService;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Shared test helper: finds or creates ONE seeded, active platform user and mints a real access token for it with the
 * application's own {@link AccessTokenService}. The user is created through the repository, so in a transactional
 * test it lives only for that test and in a non-transactional one it is committed (and reused by later tests).
 *
 * <p>Since the platform permission enforcement (T40b1) every admin request needs a permission, so the seeded admin and
 * every user minted through {@link #tokenFor} hold {@code SUPER_ADMIN} (assigned through the role service, idempotent).
 * {@link #plainTokenFor} mints a token for a user WITHOUT touching its roles: the tests of the enforcement itself use it.
 */
public class AdminTokens {

	public static final String SEEDED_EMAIL = "seeded-admin@kodicia.test";
	public static final String SEEDED_PASSWORD = "seeded-admin-password-123";

	private final PlatformUserRepository users;
	private final AccessTokenService tokens;
	private final PasswordEncoder encoder;
	private final RoleAssignmentService roles;

	public AdminTokens(PlatformUserRepository users, AccessTokenService tokens, PasswordEncoder encoder,
			RoleAssignmentService roles) {
		this.users = users;
		this.tokens = tokens;
		this.encoder = encoder;
		this.roles = roles;
	}

	/** The seeded admin, guaranteed active, not blocked and holding SUPER_ADMIN. */
	public PlatformUser seeded() {
		PlatformUser user = users.findByEmail(SEEDED_EMAIL)
				.orElseGet(() -> PlatformUser.create(SEEDED_EMAIL, encoder.encode(SEEDED_PASSWORD), "Seeded", "Admin"));
		boolean changed = user.activate();
		changed |= user.unblock();
		PlatformUser saved = user.getId() == null || changed ? users.saveAndFlush(user) : user;
		roles.assignPlatformRole(saved.getId(), SystemRoles.PLATFORM_SUPER_ADMIN);
		return saved;
	}

	/** A valid platform token for the seeded admin. */
	public String token() {
		return tokenFor(seeded());
	}

	public String bearer() {
		return "Bearer " + token();
	}

	/** A token for the user, who is first given SUPER_ADMIN (no-op when it already holds it). */
	public String tokenFor(PlatformUser user) {
		roles.assignPlatformRole(user.getId(), SystemRoles.PLATFORM_SUPER_ADMIN);
		return plainTokenFor(user);
	}

	/** A token for the user as it is: its roles are not changed. */
	public String plainTokenFor(PlatformUser user) {
		return tokens.issue(new AuthenticatedPrincipal(LoginKind.PLATFORM, user.getPublicId(), null)).token();
	}

	public String tenantToken() {
		return tokens.issue(new AuthenticatedPrincipal(LoginKind.TENANT, UUID.randomUUID(), UUID.randomUUID())).token();
	}
}
