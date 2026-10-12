package com.kodicia.billing.login;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Issues and verifies the tenant portal refresh tokens: STATELESS signed JWTs (HS256, nimbus-jose-jwt), so no table is needed.
 *
 * <ul>
 * <li><b>Never an access token.</b> The signing key is DERIVED from {@code JWT_SECRET} ({@code HMAC-SHA256(secret,
 * "kodicia-refresh-v1")}), so an access token never verifies here and a refresh token never verifies as an access token (its
 * signature fails under the access key); the claim {@code use=refresh} is a second, independent barrier.</li>
 * <li>Claims: {@code iss}, {@code sub} (user public id), {@code tid} (tenant public id), {@code kind=tenant}, {@code use},
 * {@code iat}, {@code exp}, {@code jti}, {@code sid} (when the session started, epoch seconds) and {@code pv} (a fingerprint of
 * the user's password hash: a password change revokes every refresh token of the user).</li>
 * <li><b>Rotation.</b> Every refresh issues a new token with the same {@code sid}; its expiry is the TTL, but never later than
 * {@code sid + maxSession}, so a session cannot be extended forever.</li>
 * <li>{@link #verify} returns empty for ANY problem and never throws. What is NOT here (no state): revoking one token before it
 * expires, or detecting the reuse of an already rotated token. Liveness (user and tenant active) and the password fingerprint are
 * checked by {@link TenantRefreshService} against the database on every refresh.</li>
 * </ul>
 */
@Component
public class RefreshTokenService {

	static final String USE = "use";
	static final String USE_REFRESH = "refresh";
	static final String CLAIM_SESSION = "sid";
	static final String CLAIM_PASSWORD = "pv";
	private static final String KEY_LABEL = "kodicia-refresh-v1";
	private static final Duration CLOCK_SKEW = AccessTokenService.CLOCK_SKEW;
	private static final Pattern COMPACT = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*");
	private static final Pattern UUID_TEXT = Pattern
			.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

	private final byte[] key;
	private final Duration ttl;
	private final Duration maxSession;
	private final Clock clock;

	@Autowired
	public RefreshTokenService(@Value("${kodicia.auth.jwt-secret:}") String base64Secret,
			@Value("${kodicia.auth.refresh-token-ttl:7d}") Duration ttl,
			@Value("${kodicia.auth.refresh-max-session:30d}") Duration maxSession, Clock clock) {
		this.key = derive(AccessTokenService.decodeSecret(base64Secret));
		if (ttl == null || ttl.isZero() || ttl.isNegative()) {
			throw new IllegalStateException("kodicia.auth.refresh-token-ttl must be a positive duration");
		}
		if (maxSession == null || maxSession.compareTo(ttl) < 0) {
			throw new IllegalStateException("kodicia.auth.refresh-max-session must be at least the refresh token ttl");
		}
		this.ttl = ttl;
		this.maxSession = maxSession;
		this.clock = clock;
	}

	private static byte[] derive(byte[] secret) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret, "HmacSHA256"));
			return mac.doFinal(KEY_LABEL.getBytes(StandardCharsets.UTF_8));
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("Refresh key derivation failed");
		}
	}

	/**
	 * A refresh token for the user, valid for the TTL or until the session limit, whichever comes first.
	 *
	 * @param sessionStart when the session began (the first login); a rotation passes the one it read from the old token
	 * @return null when the session is already past its limit (no token may be issued)
	 */
	public IssuedRefreshToken issue(UUID user, UUID tenant, String passwordFingerprint, Instant sessionStart) {
		Instant now = clock.instant();
		Instant limit = sessionStart.plus(maxSession);
		if (!now.isBefore(limit)) {
			return null;
		}
		Instant exp = now.plus(ttl).isBefore(limit) ? now.plus(ttl) : limit;
		JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(AccessTokenService.ISSUER).subject(user.toString())
				.claim(AccessTokenService.CLAIM_KIND, LoginKind.TENANT.claimValue())
				.claim(AccessTokenService.CLAIM_TENANT, tenant.toString()).claim(USE, USE_REFRESH)
				.claim(CLAIM_SESSION, sessionStart.getEpochSecond()).claim(CLAIM_PASSWORD, passwordFingerprint)
				.issueTime(Date.from(now)).expirationTime(Date.from(exp)).jwtID(UUID.randomUUID().toString()).build();
		try {
			SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).type(JOSEObjectType.JWT).build(), claims);
			jwt.sign(new MACSigner(key));
			return new IssuedRefreshToken(jwt.serialize(), Duration.between(now, exp).toSeconds());
		}
		catch (JOSEException e) {
			throw new IllegalStateException("Refresh token signing failed");
		}
	}

	/** Empty for ANY problem (malformed, forged, wrong key or algorithm, wrong kind or use, expired, session over). */
	public Optional<VerifiedRefreshToken> verify(String token) {
		try {
			return doVerify(token);
		}
		catch (Exception e) {
			return Optional.empty();
		}
	}

	private Optional<VerifiedRefreshToken> doVerify(String token) throws Exception {
		if (token == null || token.length() > AccessTokenService.MAX_TOKEN_LENGTH || !COMPACT.matcher(token).matches()) {
			return Optional.empty();
		}
		SignedJWT jwt = SignedJWT.parse(token);
		if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm()) || !jwt.verify(new MACVerifier(key))) {
			return Optional.empty();
		}
		JWTClaimsSet claims = jwt.getJWTClaimsSet();
		if (!AccessTokenService.ISSUER.equals(claims.getIssuer()) || !USE_REFRESH.equals(claims.getStringClaim(USE))
				|| !LoginKind.TENANT.claimValue().equals(claims.getStringClaim(AccessTokenService.CLAIM_KIND))) {
			return Optional.empty();
		}
		Instant now = clock.instant();
		Date exp = claims.getExpirationTime();
		Date iat = claims.getIssueTime();
		Long sid = claims.getLongClaim(CLAIM_SESSION);
		String fingerprint = claims.getStringClaim(CLAIM_PASSWORD);
		UUID subject = uuid(claims.getSubject());
		UUID tenant = uuid(claims.getStringClaim(AccessTokenService.CLAIM_TENANT));
		if (exp == null || iat == null || sid == null || fingerprint == null || fingerprint.isEmpty() || subject == null
				|| tenant == null || !now.isBefore(exp.toInstant().plus(CLOCK_SKEW))
				|| iat.toInstant().isAfter(now.plus(CLOCK_SKEW))) {
			return Optional.empty();
		}
		Instant sessionStart = Instant.ofEpochSecond(sid);
		if (!now.isBefore(sessionStart.plus(maxSession).plus(CLOCK_SKEW))) {
			return Optional.empty();
		}
		return Optional.of(new VerifiedRefreshToken(subject, tenant, fingerprint, sessionStart));
	}

	private static UUID uuid(String value) {
		return value != null && UUID_TEXT.matcher(value).matches() ? UUID.fromString(value) : null;
	}

	/** The fingerprint a token carries for a password hash: the start of its SHA-256, so the hash itself never leaves. */
	static String fingerprint(String passwordHash) {
		try {
			byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
					.digest(("pv1|" + passwordHash).getBytes(StandardCharsets.UTF_8));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(digest).substring(0, 22);
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException("SHA-256 is not available");
		}
	}

	/** Never includes the key. */
	@Override
	public String toString() {
		return "RefreshTokenService[ttl=" + ttl + ", maxSession=" + maxSession + "]";
	}
}
