package com.kodicia.billing.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.VerifiedAccessToken;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Both login endpoints over the real stack and database: success, the one identical 401, validation, tokens. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class LoginFlowTest {

	static final String PLATFORM_LOGIN = "/api/v1/auth/platform/login";
	static final String TENANT_LOGIN = "/api/v1/auth/tenant/login";
	static final String PASSWORD = "correct horse battery staple";
	static final String INVALID = "Invalid credentials.";

	@Autowired
	MockMvc mvc;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	UserRepository users;
	@Autowired
	TenantRepository tenants;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	AccessTokenService tokens;
	@Autowired
	EntityManager em;
	@Autowired
	com.kodicia.billing.roles.service.RoleAssignmentService roleAssignments;

	private final JsonMapper json = JsonMapper.builder().build();
	String staffEmail;
	PlatformUser staff;
	Tenant tenant;
	String userEmail;
	User tenantUser;

	@BeforeEach
	void seed() {
		String hash = encoder.encode(PASSWORD);
		staffEmail = "staff-" + UUID.randomUUID() + "@kodicia.com";
		staff = platformUsers.saveAndFlush(PlatformUser.create(staffEmail, hash, "Sta", "Ff"));
		// the token of this user opens the admin API in one test: admin endpoints now need a permission
		roleAssignments.assignPlatformRole(staff.getId(), com.kodicia.billing.roles.domain.SystemRoles.PLATFORM_SUPER_ADMIN);
		tenant = tenants.saveAndFlush(
				Tenant.create("Acme", "acme-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
		userEmail = "ana-" + UUID.randomUUID() + "@acme.com";
		tenantUser = users.saveAndFlush(User.create(tenant.getId(), userEmail, hash, "Ana", "Lopez", null, null));
	}

	private static String creds(String email, String password) {
		return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
	}

	private MvcResult login(String path, String email, String password) throws Exception {
		return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(creds(email, password)))
				.andReturn();
	}

	private JsonNode read(MvcResult result) throws Exception {
		return json.readTree(result.getResponse().getContentAsString());
	}

	/** Everything an observer could compare between two failures. */
	private Map<String, String> fingerprint(MvcResult r) throws Exception {
		Map<String, String> f = new LinkedHashMap<>();
		f.put("status", String.valueOf(r.getResponse().getStatus()));
		f.put("body", r.getResponse().getContentAsString());
		f.put("content-type", String.valueOf(r.getResponse().getContentType()));
		f.put("cache-control", String.valueOf(r.getResponse().getHeader("Cache-Control")));
		f.put("www-authenticate", String.valueOf(r.getResponse().getHeader("WWW-Authenticate")));
		f.put("header-names", String.valueOf(new java.util.TreeSet<>(r.getResponse().getHeaderNames())));
		return f;
	}

	// ---------------- success ----------------

	@Test
	void platformLoginReturnsABearerTokenForThePlatformUser() throws Exception {
		MvcResult r = login(PLATFORM_LOGIN, staffEmail, PASSWORD);
		assertThat(r.getResponse().getStatus()).isEqualTo(200);
		assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
		JsonNode body = read(r);
		assertThat(body.get("tokenType").asString()).isEqualTo("Bearer");
		assertThat(body.get("expiresIn").asLong()).isEqualTo(3600);
		assertThat(body.get("kind").asString()).isEqualTo("platform");
		assertThat(body.get("subject").asString()).isEqualTo(staff.getPublicId().toString());
		assertThat(body.size()).as("exactly the documented fields").isEqualTo(5);

		VerifiedAccessToken verified = tokens.verify(body.get("accessToken").asString()).orElseThrow();
		assertThat(verified.kind()).isEqualTo(LoginKind.PLATFORM);
		assertThat(verified.subject()).isEqualTo(staff.getPublicId());
		assertThat(r.getResponse().getContentAsString()).doesNotContain("password").doesNotContain("$2a$");

		// And the token really opens the admin API.
		mvc.perform(get("/api/v1/tenants").header("Authorization", "Bearer " + body.get("accessToken").asString()))
				.andExpect(status().isOk());
	}

	@Test
	void platformLoginRecordsTheLastLoginAndIsCaseInsensitiveOnEmail() throws Exception {
		assertThat(platformUsers.findById(staff.getId()).orElseThrow().getLastLoginAt()).isNull();

		MvcResult r = login(PLATFORM_LOGIN, staffEmail.toUpperCase(), PASSWORD);

		assertThat(r.getResponse().getStatus()).isEqualTo(200);
		em.clear();
		assertThat(platformUsers.findById(staff.getId()).orElseThrow().getLastLoginAt()).isNotNull();
	}

	@Test
	void tenantLoginReturnsATenantTokenThatCannotOpenTheAdminApi() throws Exception {
		MvcResult r = login(TENANT_LOGIN, userEmail, PASSWORD);
		assertThat(r.getResponse().getStatus()).isEqualTo(200);
		assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
		JsonNode body = read(r);
		assertThat(body.get("kind").asString()).isEqualTo("tenant");
		assertThat(body.get("tokenType").asString()).isEqualTo("Bearer");
		assertThat(body.get("expiresIn").asLong()).isEqualTo(3600);
		assertThat(body.get("subject").asString()).isEqualTo(tenantUser.getPublicId().toString());

		VerifiedAccessToken verified = tokens.verify(body.get("accessToken").asString()).orElseThrow();
		assertThat(verified.kind()).isEqualTo(LoginKind.TENANT);
		assertThat(verified.subject()).isEqualTo(tenantUser.getPublicId());
		assertThat(verified.tenantPublicId()).isEqualTo(tenant.getPublicId());

		em.clear();
		assertThat(users.findById(tenantUser.getId()).orElseThrow().getLastLoginAt()).isNotNull();

		mvc.perform(get("/api/v1/tenants").header("Authorization", "Bearer " + body.get("accessToken").asString()))
				.andExpect(status().isForbidden());
	}

	// ---------------- one identical 401 ----------------

	@Test
	void everyPlatformFailureIsTheSameFingerprint() throws Exception {
		PlatformUser inactive = PlatformUser.create("inactive-" + UUID.randomUUID() + "@kodicia.com",
				encoder.encode(PASSWORD), "In", "Active");
		inactive.deactivate();
		platformUsers.saveAndFlush(inactive);
		PlatformUser blocked = PlatformUser.create("blocked-" + UUID.randomUUID() + "@kodicia.com",
				encoder.encode(PASSWORD), "Bl", "Ocked");
		blocked.block();
		platformUsers.saveAndFlush(blocked);

		List<MvcResult> failures = new ArrayList<>();
		failures.add(login(PLATFORM_LOGIN, "nobody-" + UUID.randomUUID() + "@kodicia.com", PASSWORD));
		failures.add(login(PLATFORM_LOGIN, staffEmail, "not the password"));
		failures.add(login(PLATFORM_LOGIN, inactive.getEmail(), PASSWORD));
		failures.add(login(PLATFORM_LOGIN, blocked.getEmail(), PASSWORD));
		failures.add(login(PLATFORM_LOGIN, staffEmail, PASSWORD + "x".repeat(60)));
		failures.add(login(PLATFORM_LOGIN, userEmail, PASSWORD)); // a TENANT user is not a platform user

		Map<String, String> first = fingerprint(failures.get(0));
		assertThat(first.get("status")).isEqualTo("401");
		assertThat(first.get("content-type")).contains("application/problem+json");
		for (MvcResult f : failures) {
			assertThat(fingerprint(f)).isEqualTo(first);
			JsonNode body = read(f);
			assertThat(body.get("status").asInt()).isEqualTo(401);
			assertThat(body.get("detail").asString()).isEqualTo(INVALID);
			assertThat(f.getResponse().getContentAsString()).doesNotContain("accessToken");
		}
	}

	@Test
	void everyTenantFailureIsTheSameFingerprint() throws Exception {
		String hash = encoder.encode(PASSWORD);
		User inactive = User.create(tenant.getId(), "inactive-" + UUID.randomUUID() + "@acme.com", hash, "I", "A", null,
				null);
		inactive.deactivate();
		users.saveAndFlush(inactive);
		User blocked = User.create(tenant.getId(), "blocked-" + UUID.randomUUID() + "@acme.com", hash, "B", "L", null,
				null);
		blocked.block();
		users.saveAndFlush(blocked);

		Tenant blockedTenant = Tenant.create("Blocked", "blk-" + UUID.randomUUID(), null, null,
				UUID.randomUUID() + "@t.com");
		blockedTenant.block();
		tenants.saveAndFlush(blockedTenant);
		User ofBlockedTenant = users.saveAndFlush(
				User.create(blockedTenant.getId(), "btu-" + UUID.randomUUID() + "@acme.com", hash, "B", "T", null, null));
		Tenant inactiveTenant = Tenant.create("Inactive", "ina-" + UUID.randomUUID(), null, null,
				UUID.randomUUID() + "@t.com");
		inactiveTenant.deactivate();
		tenants.saveAndFlush(inactiveTenant);
		User ofInactiveTenant = users.saveAndFlush(
				User.create(inactiveTenant.getId(), "itu-" + UUID.randomUUID() + "@acme.com", hash, "I", "T", null, null));

		List<MvcResult> failures = new ArrayList<>();
		failures.add(login(TENANT_LOGIN, "nobody-" + UUID.randomUUID() + "@acme.com", PASSWORD));
		failures.add(login(TENANT_LOGIN, userEmail, "not the password"));
		failures.add(login(TENANT_LOGIN, inactive.getEmail(), PASSWORD));
		failures.add(login(TENANT_LOGIN, blocked.getEmail(), PASSWORD));
		failures.add(login(TENANT_LOGIN, ofBlockedTenant.getEmail(), PASSWORD));
		failures.add(login(TENANT_LOGIN, ofInactiveTenant.getEmail(), PASSWORD));
		failures.add(login(TENANT_LOGIN, userEmail, PASSWORD + "x".repeat(60)));
		failures.add(login(TENANT_LOGIN, staffEmail, PASSWORD)); // a PLATFORM user is not a tenant user

		Map<String, String> first = fingerprint(failures.get(0));
		assertThat(first.get("status")).isEqualTo("401");
		for (MvcResult f : failures) {
			assertThat(fingerprint(f)).isEqualTo(first);
			assertThat(read(f).get("detail").asString()).isEqualTo(INVALID);
		}
	}

	@Test
	void aUserWhoLosesAccessCanNoLongerLogIn() throws Exception {
		assertThat(login(PLATFORM_LOGIN, staffEmail, PASSWORD).getResponse().getStatus()).isEqualTo(200);
		staff.deactivate();
		platformUsers.saveAndFlush(staff);
		assertThat(login(PLATFORM_LOGIN, staffEmail, PASSWORD).getResponse().getStatus()).isEqualTo(401);

		assertThat(login(TENANT_LOGIN, userEmail, PASSWORD).getResponse().getStatus()).isEqualTo(200);
		tenant.block();
		tenants.saveAndFlush(tenant);
		assertThat(login(TENANT_LOGIN, userEmail, PASSWORD).getResponse().getStatus()).isEqualTo(401);
	}

	// ---------------- validation and shape ----------------

	@Test
	void blankOrMissingFieldsAre400OnBothEndpoints() throws Exception {
		for (String path : List.of(PLATFORM_LOGIN, TENANT_LOGIN)) {
			for (String body : List.of("{}", "{\"email\":\"\",\"password\":\"x\"}", "{\"email\":\"a@b.com\",\"password\":\"\"}",
					"{\"email\":\"  \",\"password\":\"  \"}", "{\"email\":\"a@b.com\"}", "{\"password\":\"x\"}",
					"{\"email\":null,\"password\":null}", creds("a".repeat(300) + "@b.com", "x"),
					creds("a@b.com", "p".repeat(1001)))) {
				mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
						.andExpect(status().isBadRequest())
						.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
			}
			mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("not json"))
					.andExpect(status().isBadRequest());
			mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)).andExpect(status().isBadRequest());
		}
	}

	@Test
	void validationErrorsNeverEchoTheSubmittedPassword() throws Exception {
		String secret = "S3cretValueThatMustNotLeak";
		MvcResult r = mvc.perform(post(PLATFORM_LOGIN).contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"\",\"password\":\"" + secret + "\"}")).andReturn();
		assertThat(r.getResponse().getStatus()).isEqualTo(400);
		assertThat(r.getResponse().getContentAsString()).doesNotContain(secret);
	}

	@Test
	void onlyPostWithJsonIsAccepted() throws Exception {
		mvc.perform(get(PLATFORM_LOGIN)).andExpect(status().isMethodNotAllowed());
		mvc.perform(get(TENANT_LOGIN)).andExpect(status().isMethodNotAllowed());
		mvc.perform(post(PLATFORM_LOGIN).contentType(MediaType.TEXT_PLAIN).content(creds(staffEmail, PASSWORD)))
				.andExpect(status().isUnsupportedMediaType());
		mvc.perform(post(PLATFORM_LOGIN).param("email", staffEmail).param("password", PASSWORD))
				.andExpect(status().is4xxClientError());
	}

	@Test
	void theTokenAppearsOnlyInTheSuccessBody() throws Exception {
		MvcResult ok = mvc.perform(post(PLATFORM_LOGIN).contentType(MediaType.APPLICATION_JSON)
				.content(creds(staffEmail, PASSWORD))).andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.accessToken").isNotEmpty())
				.andReturn();
		String token = read(ok).get("accessToken").asString();
		assertThat(ok.getResponse().getHeaderNames()).noneMatch(n -> ok.getResponse().getHeader(n).contains(token));
	}

	@Test
	void requestAndResponseObjectsNeverPrintSecrets() {
		assertThat(new LoginRequest("a@b.com", "hunter2-hunter2").toString()).doesNotContain("hunter2");
		LoginResponse response = new LoginResponse("tok.en.value", "Bearer", 3600, "platform", UUID.randomUUID());
		assertThat(response.toString()).doesNotContain("tok.en.value");
	}
}
