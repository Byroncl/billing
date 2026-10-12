package com.kodicia.billing.login;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The refresh token on its own (plain unit test, no Spring): what it carries, that it can never be mistaken for an access token
 * and the other way round (a different signing key AND a different claim), its expiry, the absolute session limit and tampering.
 */
class RefreshTokenServiceTest {

	static final String SECRET = Base64.getEncoder().encodeToString("kodicia-test-jwt-secret-0123456789abcdef".getBytes());
	static final Instant NOW = Instant.parse("2026-03-10T15:00:00Z");

	final MutableClock clock = new MutableClock(NOW);
	final RefreshTokenService refresh = new RefreshTokenService(SECRET, Duration.ofDays(7), Duration.ofDays(30), clock);
	final AccessTokenService access = new AccessTokenService(SECRET, Duration.ofMinutes(60), clock);
	final UUID user = UUID.randomUUID();
	final UUID tenant = UUID.randomUUID();

	private String issue(String fingerprint, Instant sessionStart) {
		return refresh.issue(user, tenant, fingerprint, sessionStart).token();
	}

	@Test
	void aRefreshTokenRoundTripsItsClaims() {
		IssuedRefreshToken issued = refresh.issue(user, tenant, "fp-1", NOW);

		assertThat(issued.expiresInSeconds()).isEqualTo(Duration.ofDays(7).toSeconds());
		VerifiedRefreshToken verified = refresh.verify(issued.token()).orElseThrow();
		assertThat(verified.subject()).isEqualTo(user);
		assertThat(verified.tenantPublicId()).isEqualTo(tenant);
		assertThat(verified.passwordFingerprint()).isEqualTo("fp-1");
		assertThat(verified.sessionStart()).isEqualTo(NOW);
	}

	@Test
	void aRefreshTokenIsNotAnAccessTokenAndAnAccessTokenIsNotARefreshToken() {
		String refreshToken = issue("fp", NOW);
		String accessToken = access.issue(new AuthenticatedPrincipal(LoginKind.TENANT, user, tenant)).token();

		assertThat(access.verify(refreshToken)).isEmpty();
		assertThat(refresh.verify(accessToken)).isEmpty();
	}

	@Test
	void aRefreshTokenExpiresAfterItsTtl() {
		String token = issue("fp", NOW);
		clock.set(NOW.plus(Duration.ofDays(7)).plusSeconds(31));
		assertThat(refresh.verify(token)).isEmpty();
		clock.set(NOW.plus(Duration.ofDays(7)).minusSeconds(1));
		assertThat(refresh.verify(token)).isPresent();
	}

	@Test
	void aRotatedTokenKeepsTheStartOfTheSessionAndNeverOutlivesItsLimit() {
		Instant start = NOW.minus(Duration.ofDays(29));
		IssuedRefreshToken rotated = refresh.issue(user, tenant, "fp", start);

		// 29 days into a 30 day session a new 7 day token is cut short at the session limit
		assertThat(rotated.expiresInSeconds()).isEqualTo(Duration.ofDays(1).toSeconds());
		assertThat(refresh.verify(rotated.token()).orElseThrow().sessionStart()).isEqualTo(start);
		clock.set(NOW.plus(Duration.ofDays(1)).plusSeconds(31));
		assertThat(refresh.verify(rotated.token())).isEmpty();
	}

	@Test
	void aSessionAlreadyPastItsLimitCannotGetAToken() {
		assertThat(refresh.issue(user, tenant, "fp", NOW.minus(Duration.ofDays(31)))).isNull();
	}

	@Test
	void tamperedForeignAndMalformedTokensAreRefused() {
		String token = issue("fp", NOW);
		String[] parts = token.split("\\.");
		String forgedPayload = parts[0] + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(
				("{\"iss\":\"kodicia-billing\",\"sub\":\"" + user + "\"}").getBytes()) + "." + parts[2];
		RefreshTokenService otherSecret = new RefreshTokenService(
				Base64.getEncoder().encodeToString("another-secret-another-secret-0123456".getBytes()), Duration.ofDays(7),
				Duration.ofDays(30), clock);

		assertThat(refresh.verify(forgedPayload)).isEmpty();
		assertThat(otherSecret.verify(token)).isEmpty();
		for (String bad : new String[] { null, "", "x", "a.b", "a.b.c", token + "x", " " + token }) {
			assertThat(refresh.verify(bad)).as(String.valueOf(bad)).isEqualTo(Optional.empty());
		}
	}

	@Test
	void aWeakSecretOrBadTtlFailsTheStartup() {
		org.assertj.core.api.Assertions.assertThatThrownBy(
				() -> new RefreshTokenService("c2hvcnQ=", Duration.ofDays(7), Duration.ofDays(30), clock))
				.isInstanceOf(IllegalStateException.class);
		org.assertj.core.api.Assertions.assertThatThrownBy(
				() -> new RefreshTokenService(SECRET, Duration.ZERO, Duration.ofDays(30), clock))
				.isInstanceOf(IllegalStateException.class);
		org.assertj.core.api.Assertions.assertThatThrownBy(
				() -> new RefreshTokenService(SECRET, Duration.ofDays(7), Duration.ofDays(1), clock))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void toStringNeverShowsTheSecretOrTheToken() {
		IssuedRefreshToken issued = refresh.issue(user, tenant, "fp", NOW);
		assertThat(refresh.toString()).doesNotContain(SECRET);
		assertThat(issued.toString()).doesNotContain(issued.token());
	}
}
