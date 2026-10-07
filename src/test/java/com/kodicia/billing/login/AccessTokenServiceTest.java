package com.kodicia.billing.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.auth.VerifiedAccessToken;
import com.kodicia.billing.outbox.MutableClock;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Token issue/verify: pinned HS256, issuer, kind, expiry with an injectable clock, startup secret checks. */
class AccessTokenServiceTest {

	static final Instant NOW = Instant.parse("2026-05-01T12:00:00Z");
	static final Duration TTL = Duration.ofMinutes(60);

	private final JsonMapper json = JsonMapper.builder().build();
	private MutableClock clock;
	private AccessTokenService service;
	private final UUID subject = UUID.randomUUID();
	private final UUID tenant = UUID.randomUUID();

	@BeforeEach
	void setUp() {
		clock = new MutableClock(NOW);
		service = new AccessTokenService(TestJwts.TEST_SECRET_BASE64, TTL, clock);
	}

	private JsonNode payload(String token) throws Exception {
		return json.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
	}

	private JsonNode header(String token) throws Exception {
		return json.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[0]));
	}

	private IssuedAccessToken platformToken() {
		return service.issue(new AuthenticatedPrincipal(LoginKind.PLATFORM, subject, null));
	}

	// ---- issue ----

	@Test
	void platformTokenCarriesTheDocumentedClaimsAndHeader() throws Exception {
		IssuedAccessToken issued = platformToken();

		assertThat(header(issued.token()).get("alg").asString()).isEqualTo("HS256");
		JsonNode claims = payload(issued.token());
		assertThat(claims.get("iss").asString()).isEqualTo("kodicia-billing");
		assertThat(claims.get("sub").asString()).isEqualTo(subject.toString());
		assertThat(claims.get("kind").asString()).isEqualTo("platform");
		assertThat(claims.has("tid")).isFalse();
		assertThat(claims.get("iat").asLong()).isEqualTo(NOW.getEpochSecond());
		assertThat(claims.get("exp").asLong()).isEqualTo(NOW.plus(TTL).getEpochSecond());
		assertThat(UUID.fromString(claims.get("jti").asString())).isNotNull();
		assertThat(issued.expiresInSeconds()).isEqualTo(3600);
		assertThat(issued.kind()).isEqualTo(LoginKind.PLATFORM);
		assertThat(issued.subject()).isEqualTo(subject);
	}

	@Test
	void tenantTokenCarriesTheTenantPublicId() throws Exception {
		IssuedAccessToken issued = service.issue(new AuthenticatedPrincipal(LoginKind.TENANT, subject, tenant));

		JsonNode claims = payload(issued.token());
		assertThat(claims.get("kind").asString()).isEqualTo("tenant");
		assertThat(claims.get("tid").asString()).isEqualTo(tenant.toString());
		assertThat(claims.get("sub").asString()).isEqualTo(subject.toString());
	}

	@Test
	void everyTokenHasAFreshJti() throws Exception {
		Set<String> jtis = new HashSet<>();
		for (int i = 0; i < 20; i++) {
			jtis.add(payload(platformToken().token()).get("jti").asString());
		}
		assertThat(jtis).hasSize(20);
	}

	@Test
	void issuingATenantTokenWithoutTenantIsRejected() {
		assertThatThrownBy(() -> service.issue(new AuthenticatedPrincipal(LoginKind.TENANT, subject, null)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void ttlComesFromConfiguration() {
		AccessTokenService shortLived = new AccessTokenService(TestJwts.TEST_SECRET_BASE64, Duration.ofMinutes(5),
				clock);
		IssuedAccessToken issued = shortLived.issue(new AuthenticatedPrincipal(LoginKind.PLATFORM, subject, null));
		assertThat(issued.expiresInSeconds()).isEqualTo(300);
	}

	// ---- verify: happy paths ----

	@Test
	void roundTripVerifiesPlatformAndTenantTokens() {
		Optional<VerifiedAccessToken> platform = service.verify(platformToken().token());
		assertThat(platform).isPresent();
		assertThat(platform.get().kind()).isEqualTo(LoginKind.PLATFORM);
		assertThat(platform.get().subject()).isEqualTo(subject);
		assertThat(platform.get().tenantPublicId()).isNull();

		Optional<VerifiedAccessToken> tenantToken = service
				.verify(service.issue(new AuthenticatedPrincipal(LoginKind.TENANT, subject, tenant)).token());
		assertThat(tenantToken).isPresent();
		assertThat(tenantToken.get().kind()).isEqualTo(LoginKind.TENANT);
		assertThat(tenantToken.get().tenantPublicId()).isEqualTo(tenant);
	}

	@Test
	void aHandForgedTokenWithTheRightKeyAndClaimsIsAccepted() {
		// Guards the forger itself: every rejection below is caused by the one thing the test changes.
		String token = TestJwts.hs256(TestJwts.platformClaims(subject, NOW), TestJwts.TEST_SECRET);
		assertThat(service.verify(token)).isPresent();
	}

	// ---- verify: expiry through the injected clock ----

	@Test
	void expiryAndSkewFollowTheInjectedClock() {
		String token = platformToken().token();
		clock.set(NOW.plus(TTL).minusSeconds(1));
		assertThat(service.verify(token)).as("just before exp").isPresent();

		clock.set(NOW.plus(TTL).plusSeconds(29));
		assertThat(service.verify(token)).as("inside the 30 s skew").isPresent();

		clock.set(NOW.plus(TTL).plusSeconds(31));
		assertThat(service.verify(token)).as("past the skew").isEmpty();

		clock.set(NOW.plus(TTL).plus(Duration.ofDays(2)));
		assertThat(service.verify(token)).as("long after").isEmpty();
	}

	@Test
	void tokenIssuedFarInTheFutureIsRejected() {
		Map<String, Object> claims = TestJwts.platformClaims(subject, NOW.plus(Duration.ofHours(2)));
		assertThat(service.verify(TestJwts.hs256(claims, TestJwts.TEST_SECRET))).isEmpty();
	}

	@Test
	void missingOrMalformedExpIsRejected() {
		Map<String, Object> noExp = TestJwts.platformClaims(subject, NOW);
		noExp.remove("exp");
		assertThat(service.verify(TestJwts.hs256(noExp, TestJwts.TEST_SECRET))).isEmpty();

		Map<String, Object> textExp = TestJwts.platformClaims(subject, NOW);
		textExp.put("exp", "never");
		assertThat(service.verify(TestJwts.hs256(textExp, TestJwts.TEST_SECRET))).isEmpty();
	}

	// ---- verify: algorithm pinning ----

	@Test
	void algNoneIsRejectedInEveryShape() {
		Map<String, Object> claims = TestJwts.platformClaims(subject, NOW);
		for (String alg : new String[] { "none", "None", "NONE", "nOnE" }) {
			assertThat(service.verify(TestJwts.unsecured(alg, claims))).as(alg + " empty signature").isEmpty();
			assertThat(service.verify(TestJwts.b64(TestJwts.header(alg)) + "." + TestJwts.b64(TestJwts.json(claims))))
					.as(alg + " two segments").isEmpty();
			// A forged HMAC under a "none" header must not slip through either.
			assertThat(service.verify(TestJwts.forge(TestJwts.header(alg), claims, TestJwts.TEST_SECRET)))
					.as(alg + " with a signature").isEmpty();
		}
	}

	@Test
	void anyAlgorithmOtherThanHs256IsRejectedEvenWithTheRightKey() {
		Map<String, Object> claims = TestJwts.platformClaims(subject, NOW);
		assertThat(service.verify(TestJwts.signed("HS384", claims, TestJwts.TEST_SECRET))).as("HS384").isEmpty();
		assertThat(service.verify(TestJwts.signed("HS512", claims, TestJwts.TEST_SECRET))).as("HS512").isEmpty();
		for (String alg : new String[] { "RS256", "ES256", "PS256", "EdDSA", "HS256 ", "hs256", "", "HS1" }) {
			assertThat(service.verify(TestJwts.forge(TestJwts.header(alg), claims, TestJwts.TEST_SECRET)))
					.as("alg=" + alg).isEmpty();
		}
	}

	@Test
	void headerWithoutAlgOrWithACritExtensionIsRejected() {
		Map<String, Object> claims = TestJwts.platformClaims(subject, NOW);
		assertThat(service.verify(TestJwts.forge("{\"typ\":\"JWT\"}", claims, TestJwts.TEST_SECRET))).isEmpty();
		assertThat(service.verify(
				TestJwts.forge("{\"alg\":\"HS256\",\"crit\":[\"exp\"],\"exp\":1}", claims, TestJwts.TEST_SECRET)))
				.isEmpty();
	}

	// ---- verify: signature ----

	@Test
	void wrongKeyAndTamperedTokensAreRejected() {
		Map<String, Object> claims = TestJwts.platformClaims(subject, NOW);
		assertThat(service.verify(TestJwts.hs256(claims, TestJwts.OTHER_SECRET))).as("wrong key").isEmpty();

		String valid = platformToken().token();
		Map<String, Object> escalated = TestJwts.platformClaims(UUID.randomUUID(), NOW);
		assertThat(service.verify(TestJwts.withPayload(valid, escalated))).as("payload swapped").isEmpty();

		String[] parts = valid.split("\\.");
		assertThat(service.verify(parts[0] + "." + parts[1] + ".")).as("signature stripped").isEmpty();
		assertThat(service.verify(parts[0] + "." + parts[1] + "." + TestJwts.b64("garbage"))).as("garbage sig")
				.isEmpty();
		// Flip one bit of a middle BYTE of the decoded signature: editing the last base64url character is not
		// deterministic because its low bits are padding that a lenient decoder ignores.
		byte[] signature = Base64.getUrlDecoder().decode(parts[2]);
		byte[] tamperedSignature = signature.clone();
		tamperedSignature[16] ^= 0x01;
		assertThat(tamperedSignature).as("decoded bytes really differ").isNotEqualTo(signature);
		String flipped = Base64.getUrlEncoder().withoutPadding().encodeToString(tamperedSignature);
		assertThat(flipped).as("tampered signature text differs").isNotEqualTo(parts[2]);
		assertThat(service.verify(parts[0] + "." + parts[1] + "." + flipped)).as("one bit of the signature").isEmpty();
	}

	@Test
	void aTokenSignedWithTheRawBase64TextOfTheSecretIsRejected() {
		// The key is the DECODED bytes: signing with the base64 string must not verify.
		Map<String, Object> claims = TestJwts.platformClaims(subject, NOW);
		byte[] asText = TestJwts.TEST_SECRET_BASE64.getBytes(StandardCharsets.UTF_8);
		assertThat(service.verify(TestJwts.hs256(claims, asText))).isEmpty();
	}

	// ---- verify: claims ----

	@Test
	void wrongOrMissingIssuerIsRejected() {
		Map<String, Object> wrong = TestJwts.platformClaims(subject, NOW);
		wrong.put("iss", "someone-else");
		assertThat(service.verify(TestJwts.hs256(wrong, TestJwts.TEST_SECRET))).isEmpty();

		Map<String, Object> missing = TestJwts.platformClaims(subject, NOW);
		missing.remove("iss");
		assertThat(service.verify(TestJwts.hs256(missing, TestJwts.TEST_SECRET))).isEmpty();

		Map<String, Object> caseVariant = TestJwts.platformClaims(subject, NOW);
		caseVariant.put("iss", "Kodicia-Billing");
		assertThat(service.verify(TestJwts.hs256(caseVariant, TestJwts.TEST_SECRET))).isEmpty();
	}

	@Test
	void wrongOrMissingKindIsRejected() {
		for (String kind : new String[] { "admin", "PLATFORM", "Platform", "", "platform,tenant", "root" }) {
			Map<String, Object> claims = TestJwts.platformClaims(subject, NOW);
			claims.put("kind", kind);
			assertThat(service.verify(TestJwts.hs256(claims, TestJwts.TEST_SECRET))).as("kind=" + kind).isEmpty();
		}
		Map<String, Object> missing = TestJwts.platformClaims(subject, NOW);
		missing.remove("kind");
		assertThat(service.verify(TestJwts.hs256(missing, TestJwts.TEST_SECRET))).isEmpty();

		Map<String, Object> numeric = TestJwts.platformClaims(subject, NOW);
		numeric.put("kind", 1);
		assertThat(service.verify(TestJwts.hs256(numeric, TestJwts.TEST_SECRET))).isEmpty();
	}

	@Test
	void subjectMustBeAUuidAndATenantTokenNeedsATenantId() {
		Map<String, Object> missingSub = TestJwts.platformClaims(subject, NOW);
		missingSub.remove("sub");
		assertThat(service.verify(TestJwts.hs256(missingSub, TestJwts.TEST_SECRET))).isEmpty();

		for (String sub : new String[] { "1", "admin", "", "not-a-uuid" }) {
			Map<String, Object> claims = TestJwts.platformClaims(subject, NOW);
			claims.put("sub", sub);
			assertThat(service.verify(TestJwts.hs256(claims, TestJwts.TEST_SECRET))).as("sub=" + sub).isEmpty();
		}

		Map<String, Object> noTid = TestJwts.tenantClaims(subject, tenant, NOW);
		noTid.remove("tid");
		assertThat(service.verify(TestJwts.hs256(noTid, TestJwts.TEST_SECRET))).isEmpty();

		Map<String, Object> badTid = TestJwts.tenantClaims(subject, tenant, NOW);
		badTid.put("tid", "nope");
		assertThat(service.verify(TestJwts.hs256(badTid, TestJwts.TEST_SECRET))).isEmpty();
	}

	@Test
	void garbageInputIsRejectedWithoutThrowing() {
		String valid = platformToken().token();
		for (String input : new String[] { null, "", " ", "abc", "a.b", "a.b.c", "a.b.c.d", "....", valid + ".x",
				"Bearer " + valid, " " + valid, valid + " ", "\u0000", "e30.e30.e30", "x".repeat(10_000),
				valid.replace('.', ',') }) {
			assertThat(service.verify(input)).as("input=" + (input == null ? "null" : input.length() + " chars"))
					.isEmpty();
		}
	}

	// ---- startup ----

	@Test
	void missingBlankInvalidOrShortSecretsFailFast() {
		for (String secret : new String[] { null, "", "   ", "%%%not-base64%%%",
				Base64.getEncoder().encodeToString(new byte[31]), Base64.getEncoder().encodeToString(new byte[0]) }) {
			assertThatThrownBy(() -> new AccessTokenService(secret, TTL, clock)).as("secret=" + secret)
					.isInstanceOf(IllegalStateException.class).hasMessageContaining("JWT_SECRET")
					.hasMessageNotContaining("%%%");
		}
	}

	@Test
	void aThirtyTwoByteSecretIsEnough() {
		String exactly32 = Base64.getEncoder().encodeToString(new byte[32]);
		assertThat(new AccessTokenService(exactly32, TTL, clock)).isNotNull();
	}

	@Test
	void nonPositiveTtlFailsFast() {
		assertThatThrownBy(() -> new AccessTokenService(TestJwts.TEST_SECRET_BASE64, Duration.ZERO, clock))
				.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> new AccessTokenService(TestJwts.TEST_SECRET_BASE64, Duration.ofMinutes(-1), clock))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void secretNeverAppearsInToStringOrIssuedTokenToString() {
		assertThat(service.toString()).doesNotContain(TestJwts.TEST_SECRET_BASE64)
				.doesNotContain(new String(TestJwts.TEST_SECRET, StandardCharsets.UTF_8));
		IssuedAccessToken issued = platformToken();
		assertThat(issued.toString()).doesNotContain(issued.token());
	}
}
