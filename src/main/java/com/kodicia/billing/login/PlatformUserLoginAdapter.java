package com.kodicia.billing.login;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.platform.service.PlatformUserService;
import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Login source for Kodicia staff: the {@code platform_users} table. Emails are matched trimmed and lowercase. */
@Component
public class PlatformUserLoginAdapter implements LoginAdapter {

	private final PlatformUserRepository users;
	private final CredentialVerifier verifier;
	private final Clock clock;

	public PlatformUserLoginAdapter(PlatformUserRepository users, CredentialVerifier verifier, Clock clock) {
		this.users = users;
		this.verifier = verifier;
		this.clock = clock;
	}

	@Override
	public LoginKind kind() {
		return LoginKind.PLATFORM;
	}

	@Override
	public Optional<AuthenticatedPrincipal> authenticate(String email, String password, boolean recordLogin) {
		String normalized = PlatformUserService.normalizeEmail(email);
		Optional<PlatformUser> found = normalized == null || normalized.isEmpty() ? Optional.empty()
				: users.findByEmail(normalized);
		// Exactly one BCrypt verification (against a dummy hash for an unknown email), then the state checks.
		boolean passwordOk = verifier.verify(password, found.map(PlatformUser::getPasswordHash).orElse(null));
		if (!passwordOk) {
			return Optional.empty();
		}
		PlatformUser user = found.get();
		if (!user.isActive() || user.isBlocked()) {
			return Optional.empty();
		}
		if (recordLogin) {
			users.recordLogin(user.getId(), clock.instant());
		}
		return Optional.of(new AuthenticatedPrincipal(LoginKind.PLATFORM, user.getPublicId(), null));
	}
}
