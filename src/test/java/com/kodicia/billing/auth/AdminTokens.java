package com.kodicia.billing.auth;

import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.login.AuthenticatedPrincipal;
import com.kodicia.billing.login.LoginKind;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Shared test helper: finds or creates ONE seeded, active platform user and mints a real access token for it with the
 * application's own {@link AccessTokenService}. The user is created through the repository, so in a transactional
 * test it lives only for that test and in a non-transactional one it is committed (and reused by later tests).
 */
public class AdminTokens {

	public static final String SEEDED_EMAIL = "seeded-admin@kodicia.test";
	public static final String SEEDED_PASSWORD = "seeded-admin-password-123";

	private final PlatformUserRepository users;
	private final AccessTokenService tokens;
	private final PasswordEncoder encoder;

	public AdminTokens(PlatformUserRepository users, AccessTokenService tokens, PasswordEncoder encoder) {
		this.users = users;
		this.tokens = tokens;
		this.encoder = encoder;
	}

	/** The seeded admin, guaranteed active and not blocked. */
	public PlatformUser seeded() {
		PlatformUser user = users.findByEmail(SEEDED_EMAIL)
				.orElseGet(() -> PlatformUser.create(SEEDED_EMAIL, encoder.encode(SEEDED_PASSWORD), "Seeded", "Admin"));
		boolean changed = user.activate();
		changed |= user.unblock();
		return user.getId() == null || changed ? users.saveAndFlush(user) : user;
	}

	/** A valid platform token for the seeded admin. */
	public String token() {
		return tokenFor(seeded());
	}

	public String bearer() {
		return "Bearer " + token();
	}

	public String tokenFor(PlatformUser user) {
		return tokens.issue(new AuthenticatedPrincipal(LoginKind.PLATFORM, user.getPublicId(), null)).token();
	}

	public String tenantToken() {
		return tokens.issue(new AuthenticatedPrincipal(LoginKind.TENANT, UUID.randomUUID(), UUID.randomUUID())).token();
	}
}
