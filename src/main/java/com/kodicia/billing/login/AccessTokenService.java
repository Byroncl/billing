package com.kodicia.billing.login;

import com.kodicia.billing.auth.AccessTokenVerifier;
import com.kodicia.billing.auth.VerifiedAccessToken;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Issues and verifies the access tokens (compact JWS, HS256) with the vetted nimbus-jose-jwt library; nothing about
 * JWTs is parsed or signed by hand.
 *
 * <ul>
 * <li>Signed with {@code JWT_SECRET} (base64, at least 32 bytes). A missing, malformed or short secret fails the
 * startup. The secret is never logged, never part of {@code toString} and never leaves this class.</li>
 * <li>Claims: {@code iss=kodicia-billing}, {@code sub} (public id), {@code kind} ({@code platform|tenant}),
 * {@code tid} (tenant public id, tenant kind only), {@code iat}, {@code exp} and {@code jti}.</li>
 * <li>Verification pins the algorithm to HS256 (so {@code none}, HS384/512 and every asymmetric algorithm are
 * rejected before any signature work), checks the signature, the issuer, {@code iat}, {@code exp} (30 s skew) and the
 * kind. Time comes from the injected {@link Clock}.</li>
 * <li>{@link #verify} returns empty for ANY problem and never throws; the reason is deliberately not exposed.</li>
 * </ul>
 */
@Component
public class AccessTokenService implements AccessTokenVerifier {

	public static final String ISSUER = "kodicia-billing";
	public static final String CLAIM_KIND = "kind";
	public static final String CLAIM_TENANT = "tid";
	static final int MIN_SECRET_BYTES = 32;
	static final Duration CLOCK_SKEW = Duration.ofSeconds(30);
	static final int MAX_TOKEN_LENGTH = 4096;
	private static final String INVALID_SECRET = "JWT_SECRET must be a base64-encoded key of at least "
			+ MIN_SECRET_BYTES + " bytes";
	/** Three base64url segments and nothing else: no whitespace, no prefix, no suffix. */
	private static final Pattern COMPACT = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*");
	/** Canonical textual UUID only ({@link UUID#fromString} alone also accepts shortened forms). */
	private static final Pattern UUID_TEXT = Pattern
			.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

	private final byte[] secret;
	private final Duration ttl;
	private final Clock clock;

	public AccessTokenService(@Value("${kodicia.auth.jwt-secret:}") String base64Secret,
			@Value("${kodicia.auth.access-token-ttl:60m}") Duration ttl, Clock clock) {
		this.secret = decodeSecret(base64Secret);
		if (ttl == null || ttl.isZero() || ttl.isNegative()) {
			throw new IllegalStateException("kodicia.auth.access-token-ttl must be a positive duration");
		}
		this.ttl = ttl;
		this.clock = clock;
	}

	static byte[] decodeSecret(String base64Secret) {
		if (base64Secret == null || base64Secret.isBlank()) {
			throw new IllegalStateException(INVALID_SECRET);
		}
		byte[] bytes;
		try {
			bytes = Base64.getDecoder().decode(base64Secret.trim());
		} catch (IllegalArgumentException e) {
			throw new IllegalStateException(INVALID_SECRET);
		}
		if (bytes.length < MIN_SECRET_BYTES) {
			throw new IllegalStateException(INVALID_SECRET);
		}
		return bytes;
	}

	public IssuedAccessToken issue(AuthenticatedPrincipal principal) {
		if (principal.kind() == LoginKind.TENANT && principal.tenantPublicId() == null) {
			throw new IllegalArgumentException("A tenant token needs a tenant");
		}
		Instant now = clock.instant();
		JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer(ISSUER)
				.subject(principal.subject().toString()).claim(CLAIM_KIND, principal.kind().claimValue())
				.issueTime(Date.from(now)).expirationTime(Date.from(now.plus(ttl)))
				.jwtID(UUID.randomUUID().toString());
		if (principal.kind() == LoginKind.TENANT) {
			claims.claim(CLAIM_TENANT, principal.tenantPublicId().toString());
		}
		try {
			SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).type(JOSEObjectType.JWT).build(),
					claims.build());
			jwt.sign(new MACSigner(secret));
			return new IssuedAccessToken(jwt.serialize(), ttl.toSeconds(), principal.kind(), principal.subject(),
					principal.tenantPublicId());
		} catch (JOSEException e) {
			throw new IllegalStateException("Access token signing failed");
		}
	}

	@Override
	public Optional<VerifiedAccessToken> verify(String token) {
		try {
			return doVerify(token);
		} catch (Exception e) {
			// Parse errors, unsupported headers, wrongly typed claims...: every problem is the same refusal.
			return Optional.empty();
		}
	}

	private Optional<VerifiedAccessToken> doVerify(String token) throws Exception {
		if (token == null || token.length() > MAX_TOKEN_LENGTH || !COMPACT.matcher(token).matches()) {
			return Optional.empty();
		}
		SignedJWT jwt = SignedJWT.parse(token);
		// Pin the algorithm BEFORE touching the signature: the token never chooses how it is verified.
		if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())) {
			return Optional.empty();
		}
		if (!jwt.verify(new MACVerifier(secret))) {
			return Optional.empty();
		}
		JWTClaimsSet claims = jwt.getJWTClaimsSet();
		if (!ISSUER.equals(claims.getIssuer())) {
			return Optional.empty();
		}
		Instant now = clock.instant();
		Date exp = claims.getExpirationTime();
		Date iat = claims.getIssueTime();
		if (exp == null || iat == null || !now.isBefore(exp.toInstant().plus(CLOCK_SKEW))
				|| iat.toInstant().isAfter(now.plus(CLOCK_SKEW))) {
			return Optional.empty();
		}
		Optional<LoginKind> kind = LoginKind.fromClaim(claims.getStringClaim(CLAIM_KIND));
		UUID subject = uuid(claims.getSubject());
		if (kind.isEmpty() || subject == null) {
			return Optional.empty();
		}
		UUID tenant = null;
		if (kind.get() == LoginKind.TENANT) {
			tenant = uuid(claims.getStringClaim(CLAIM_TENANT));
			if (tenant == null) {
				return Optional.empty();
			}
		}
		return Optional.of(new VerifiedAccessToken(kind.get(), subject, tenant));
	}

	private static UUID uuid(String value) {
		return value != null && UUID_TEXT.matcher(value).matches() ? UUID.fromString(value) : null;
	}

	/** Never includes the secret. */
	@Override
	public String toString() {
		return "AccessTokenService[issuer=" + ISSUER + ", ttl=" + ttl + "]";
	}
}
