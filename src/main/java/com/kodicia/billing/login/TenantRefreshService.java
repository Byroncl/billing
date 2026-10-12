package com.kodicia.billing.login;

import com.kodicia.billing.auth.TenantUserLookup;
import com.kodicia.billing.users.domain.User;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * The tenant portal session: hands out the refresh token at login and turns a refresh token into a new access token plus a new
 * refresh token (rotation). Stateless: every refresh re-reads the database instead of trusting the token.
 *
 * <p>A refresh succeeds only when ALL hold: the token is a valid refresh token (see {@link RefreshTokenService}); the user exists
 * and is active and not blocked and so is its tenant, and that tenant is the one the token claims (the same live check as every
 * portal request, {@link TenantUserLookup}); the password has not changed since the token was cut (a fingerprint of the stored
 * hash); and the session is within its absolute limit. Anything else is the one {@link InvalidRefreshTokenException}. Roles are
 * not in any token: the new access token gets the permissions the user holds NOW, like every request.
 *
 * <p>Known limits of a stateless design (recommended fix, a refresh token table, is a migration): there is no per-token
 * revocation or logout before expiry, and a stolen rotated token cannot be detected as reused. Deactivating or blocking the user
 * or its tenant and changing the password revoke everything within one refresh.
 */
@Service
public class TenantRefreshService {

	/** The result of a login or a refresh for the portal: the refresh token and the tenant's internal id. */
	public record Session(IssuedRefreshToken refresh, Long tenantId) {
	}

	/** A refreshed session: the new access token and the session behind it. */
	public record Refreshed(IssuedAccessToken access, Session session) {
	}

	private final RefreshTokenService refreshTokens;
	private final AccessTokenService accessTokens;
	private final TenantUserLoginRepository users;
	private final TenantUserLookup liveness;
	private final Clock clock;

	public TenantRefreshService(RefreshTokenService refreshTokens, AccessTokenService accessTokens,
			TenantUserLoginRepository users, TenantUserLookup liveness, Clock clock) {
		this.refreshTokens = refreshTokens;
		this.accessTokens = accessTokens;
		this.users = users;
		this.liveness = liveness;
		this.clock = clock;
	}

	/** The refresh token of a user that just logged in (the session starts now). Empty when the user cannot be found. */
	public Optional<Session> startSession(UUID userPublicId, UUID tenantPublicId) {
		return users.findByPublicId(userPublicId).map(user -> new Session(
				refreshTokens.issue(userPublicId, tenantPublicId, RefreshTokenService.fingerprint(user.getPasswordHash()),
						clock.instant()),
				user.getTenantId()));
	}

	/** @throws InvalidRefreshTokenException for every failure alike */
	public Refreshed refresh(String token) {
		VerifiedRefreshToken verified = refreshTokens.verify(token).orElseThrow(InvalidRefreshTokenException::new);
		if (liveness.findLive(verified.subject(), verified.tenantPublicId()).isEmpty()) {
			throw new InvalidRefreshTokenException();
		}
		User user = users.findByPublicId(verified.subject()).orElseThrow(InvalidRefreshTokenException::new);
		String current = RefreshTokenService.fingerprint(user.getPasswordHash());
		if (!MessageDigest.isEqual(current.getBytes(StandardCharsets.UTF_8),
				verified.passwordFingerprint().getBytes(StandardCharsets.UTF_8))) {
			throw new InvalidRefreshTokenException();
		}
		IssuedRefreshToken rotated = refreshTokens.issue(verified.subject(), verified.tenantPublicId(), current,
				verified.sessionStart());
		if (rotated == null) {
			throw new InvalidRefreshTokenException();
		}
		IssuedAccessToken access = accessTokens
				.issue(new AuthenticatedPrincipal(LoginKind.TENANT, verified.subject(), verified.tenantPublicId()));
		return new Refreshed(access, new Session(rotated, user.getTenantId()));
	}
}
