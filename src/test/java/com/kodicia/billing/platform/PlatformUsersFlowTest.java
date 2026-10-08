package com.kodicia.billing.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.AdminAuthTestConfig;
import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The platform users API over the real stack, called as the seeded platform admin. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import(AdminAuthTestConfig.class)
class PlatformUsersFlowTest {

	static final String BASE = "/api/v1/platform-users";
	static final String PASSWORD = "a-long-enough-password";

	@Autowired
	MockMvc mvc;
	@Autowired
	AdminTokens admin;
	@Autowired
	PlatformUserRepository repository;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	EntityManager em;
	@Autowired
	org.springframework.jdbc.core.JdbcTemplate jdbc;

	private final JsonMapper json = JsonMapper.builder().build();
	PlatformUser caller;

	@BeforeEach
	void seed() {
		caller = admin.seeded();
	}

	private static String body(String email, String password, String first, String last) {
		return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\",\"firstName\":\"" + first
				+ "\",\"lastName\":\"" + last + "\"}";
	}

	private JsonNode create(String email, String password) throws Exception {
		MvcResult r = mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON)
				.content(body(email, password, "Pat", "Staff"))).andExpect(status().isCreated()).andReturn();
		return json.readTree(r.getResponse().getContentAsString());
	}

	private String uniqueEmail() {
		return "pat-" + UUID.randomUUID() + "@kodicia.com";
	}

	private int loginStatus(String email, String password) throws Exception {
		return mvc.perform(post("/api/v1/auth/platform/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}")).andReturn().getResponse()
				.getStatus();
	}

	// ---------------- create / read ----------------

	@Test
	void createReturns201WithoutAnySecretAndStoresABcryptHash() throws Exception {
		String email = uniqueEmail();
		MvcResult r = mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON)
				.content(body(email.toUpperCase(), PASSWORD, "Pat", "Staff"))).andExpect(status().isCreated())
				.andExpect(jsonPath("$.email").value(email)).andExpect(jsonPath("$.firstName").value("Pat"))
				.andExpect(jsonPath("$.lastName").value("Staff")).andExpect(jsonPath("$.active").value(true))
				.andExpect(jsonPath("$.blocked").value(false)).andExpect(jsonPath("$.lastLoginAt").doesNotExist())
				.andExpect(jsonPath("$.createdAt").isNotEmpty()).andExpect(jsonPath("$.updatedAt").isNotEmpty())
				.andExpect(jsonPath("$.version").value(0)).andExpect(jsonPath("$.password").doesNotExist())
				.andExpect(jsonPath("$.passwordHash").doesNotExist()).andExpect(jsonPath("$.id").doesNotExist())
				.andReturn();
		JsonNode created = json.readTree(r.getResponse().getContentAsString());
		String publicId = created.get("publicId").asString();
		assertThat(r.getResponse().getHeader("Location")).isEqualTo(BASE + "/" + publicId);
		assertThat(r.getResponse().getContentAsString()).doesNotContain(PASSWORD).doesNotContain("$2");

		PlatformUser stored = repository.findByPublicId(UUID.fromString(publicId)).orElseThrow();
		assertThat(stored.getPasswordHash()).startsWith("$2").isNotEqualTo(PASSWORD);
		assertThat(encoder.matches(PASSWORD, stored.getPasswordHash())).isTrue();
		assertThat(loginStatus(email, PASSWORD)).as("the new user can log in").isEqualTo(200);
	}

	@Test
	void createValidatesEmailNamesAndPasswordPolicy() throws Exception {
		String ok = uniqueEmail();
		String twelve = "123456789012";
		String eleven = "12345678901";
		String seventyTwo = "a".repeat(72);
		String seventyThreeBytes = "a".repeat(73);
		String multiByte = "é".repeat(37); // 37 chars but 74 UTF-8 bytes: over the BCrypt limit
		String[] bad = { body(ok, eleven, "P", "S"), body(ok, seventyThreeBytes, "P", "S"), body(ok, multiByte, "P", "S"),
				body("not-an-email", PASSWORD, "P", "S"), body("", PASSWORD, "P", "S"), body(ok, "", "P", "S"),
				body(ok, PASSWORD, "", "S"), body(ok, PASSWORD, "P", ""), body(ok, PASSWORD, " ", "S"),
				body(ok, PASSWORD, "x".repeat(101), "S"), body(ok, PASSWORD, "P", "x".repeat(101)),
				body("a".repeat(250) + "@kodicia.com", PASSWORD, "P", "S"), "{}", "not json",
				"{\"email\":\"" + ok + "\"}" };
		for (String b : bad) {
			mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(b))
					.andExpect(status().isBadRequest());
		}
		assertThat(repository.findByEmail(ok)).isEmpty();

		mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(body(ok, twelve, "P", "S")))
				.andExpect(status().isCreated());
		mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON)
				.content(body(uniqueEmail(), seventyTwo, "P", "S"))).andExpect(status().isCreated());
	}

	@Test
	void validationErrorsNeverEchoThePassword() throws Exception {
		String secret = "short-pw-1";
		MvcResult r = mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON)
				.content(body(uniqueEmail(), secret, "P", "S"))).andExpect(status().isBadRequest()).andReturn();
		assertThat(r.getResponse().getContentAsString()).doesNotContain(secret);
	}

	@Test
	void duplicateEmailIs409EvenWithDifferentCase() throws Exception {
		String email = uniqueEmail();
		create(email, PASSWORD);
		mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(body(email, PASSWORD, "P", "S")))
				.andExpect(status().isConflict());
		mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON)
				.content(body(email.toUpperCase(), PASSWORD, "P", "S"))).andExpect(status().isConflict());
	}

	@Test
	void getByPublicIdAndUnknownAndMalformedIds() throws Exception {
		JsonNode created = create(uniqueEmail(), PASSWORD);
		String id = created.get("publicId").asString();

		mvc.perform(get(BASE + "/" + id)).andExpect(status().isOk()).andExpect(jsonPath("$.publicId").value(id))
				.andExpect(jsonPath("$.passwordHash").doesNotExist());
		mvc.perform(get(BASE + "/" + UUID.randomUUID())).andExpect(status().isNotFound());
		mvc.perform(get(BASE + "/not-a-uuid")).andExpect(status().isBadRequest());
	}

	// ---------------- list ----------------

	@Test
	void listFiltersPaginatesAndNeverReturnsHashes() throws Exception {
		String tag = UUID.randomUUID().toString().substring(0, 8);
		JsonNode a = create("zed-" + tag + "@kodicia.com", PASSWORD);
		JsonNode b = create("amy-" + tag + "@kodicia.com", PASSWORD);
		mvc.perform(post(BASE + "/" + b.get("publicId").asString() + "/deactivate")).andExpect(status().isOk());
		mvc.perform(post(BASE + "/" + a.get("publicId").asString() + "/block")).andExpect(status().isOk());

		MvcResult all = mvc.perform(get(BASE).param("email", tag).param("sort", "email,asc"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
				.andExpect(jsonPath("$.content[0].email").value("amy-" + tag + "@kodicia.com"))
				.andExpect(jsonPath("$.content[1].email").value("zed-" + tag + "@kodicia.com")).andReturn();
		assertThat(all.getResponse().getContentAsString()).doesNotContain("passwordHash").doesNotContain("$2");

		mvc.perform(get(BASE).param("email", tag).param("active", "false")).andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.content[0].email").value("amy-" + tag + "@kodicia.com"));
		mvc.perform(get(BASE).param("email", tag).param("blocked", "true")).andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.content[0].email").value("zed-" + tag + "@kodicia.com"));
		mvc.perform(get(BASE).param("email", tag).param("size", "1").param("page", "1").param("sort", "email,asc"))
				.andExpect(jsonPath("$.content.length()").value(1)).andExpect(jsonPath("$.totalPages").value(2))
				.andExpect(jsonPath("$.content[0].email").value("zed-" + tag + "@kodicia.com"));
		mvc.perform(get(BASE).param("name", "pat").param("email", tag)).andExpect(jsonPath("$.totalElements").value(2));
		mvc.perform(get(BASE).param("name", "no-such-name-" + tag)).andExpect(jsonPath("$.totalElements").value(0));
		// LIKE wildcards are literal.
		mvc.perform(get(BASE).param("email", "%")).andExpect(jsonPath("$.totalElements").value(0));
	}

	@Test
	void listRejectsBadPagingAndSorting() throws Exception {
		mvc.perform(get(BASE).param("page", "-1")).andExpect(status().isBadRequest());
		mvc.perform(get(BASE).param("size", "0")).andExpect(status().isBadRequest());
		mvc.perform(get(BASE).param("size", "101")).andExpect(status().isBadRequest());
		mvc.perform(get(BASE).param("sort", "passwordHash,asc")).andExpect(status().isBadRequest());
		mvc.perform(get(BASE).param("sort", "email,sideways")).andExpect(status().isBadRequest());
	}

	// ---------------- update ----------------

	@Test
	void patchUpdatesNamesOnlyAndValidates() throws Exception {
		JsonNode created = create(uniqueEmail(), PASSWORD);
		String id = created.get("publicId").asString();

		mvc.perform(patch(BASE + "/" + id).contentType(MediaType.APPLICATION_JSON).content("{\"firstName\":\"Pia\"}"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.firstName").value("Pia"))
				.andExpect(jsonPath("$.lastName").value("Staff")).andExpect(jsonPath("$.email").value(created.get("email").asString()));
		mvc.perform(patch(BASE + "/" + id).contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"hijack@kodicia.com\",\"lastName\":\"Boss\"}")).andExpect(status().isOk())
				.andExpect(jsonPath("$.lastName").value("Boss"))
				.andExpect(jsonPath("$.email").value(created.get("email").asString()));
		mvc.perform(patch(BASE + "/" + id).contentType(MediaType.APPLICATION_JSON).content("{\"firstName\":\" \"}"))
				.andExpect(status().isBadRequest());
		mvc.perform(patch(BASE + "/" + id).contentType(MediaType.APPLICATION_JSON)
				.content("{\"firstName\":\"" + "x".repeat(101) + "\"}")).andExpect(status().isBadRequest());
		mvc.perform(patch(BASE + "/" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isNotFound());
	}

	@Test
	void thereIsNoDeleteEndpoint() throws Exception {
		JsonNode created = create(uniqueEmail(), PASSWORD);
		mvc.perform(delete(BASE + "/" + created.get("publicId").asString())).andExpect(status().isMethodNotAllowed());
	}

	// ---------------- state transitions ----------------

	@Test
	void deactivateBlockActivateUnblockAnotherUserAreIdempotentAndImmediate() throws Exception {
		JsonNode created = create(uniqueEmail(), PASSWORD);
		String id = created.get("publicId").asString();
		PlatformUser target = repository.findByPublicId(UUID.fromString(id)).orElseThrow();
		String token = admin.tokenFor(target);
		mvc.perform(get("/api/v1/tenants").header("Authorization", "Bearer " + token)).andExpect(status().isOk());

		mvc.perform(post(BASE + "/" + id + "/deactivate")).andExpect(status().isOk())
				.andExpect(jsonPath("$.active").value(false));
		mvc.perform(post(BASE + "/" + id + "/deactivate")).andExpect(status().isOk())
				.andExpect(jsonPath("$.active").value(false));
		mvc.perform(get("/api/v1/tenants").header("Authorization", "Bearer " + token))
				.andExpect(status().isUnauthorized());
		assertThat(loginStatus(created.get("email").asString(), PASSWORD)).isEqualTo(401);

		mvc.perform(post(BASE + "/" + id + "/activate")).andExpect(status().isOk())
				.andExpect(jsonPath("$.active").value(true));
		mvc.perform(get("/api/v1/tenants").header("Authorization", "Bearer " + token)).andExpect(status().isOk());

		mvc.perform(post(BASE + "/" + id + "/block")).andExpect(status().isOk())
				.andExpect(jsonPath("$.blocked").value(true));
		mvc.perform(get("/api/v1/tenants").header("Authorization", "Bearer " + token))
				.andExpect(status().isUnauthorized());
		assertThat(loginStatus(created.get("email").asString(), PASSWORD)).isEqualTo(401);

		mvc.perform(post(BASE + "/" + id + "/unblock")).andExpect(status().isOk())
				.andExpect(jsonPath("$.blocked").value(false));
		mvc.perform(post(BASE + "/" + id + "/unblock")).andExpect(status().isOk());
		mvc.perform(get("/api/v1/tenants").header("Authorization", "Bearer " + token)).andExpect(status().isOk());
		assertThat(loginStatus(created.get("email").asString(), PASSWORD)).isEqualTo(200);
	}

	@Test
	void unknownIdsAre404ForEveryTransition() throws Exception {
		for (String action : new String[] { "activate", "deactivate", "block", "unblock" }) {
			mvc.perform(post(BASE + "/" + UUID.randomUUID() + "/" + action)).andExpect(status().isNotFound());
			mvc.perform(post(BASE + "/not-a-uuid/" + action)).andExpect(status().isBadRequest());
		}
	}

	// ---------------- last SUPER_ADMIN rule (T40b2 replaced the old "no self lock-out" rule) ----------------

	/** Makes every other holder of SUPER_ADMIN inactive inside this (rolled back) transaction: the caller is the only one. */
	private void callerIsTheOnlyActiveSuperAdmin() {
		em.flush();
		jdbc.update("update platform_users set is_active = false where id <> ? and id in (select ur.platform_user_id from "
				+ "platform_user_roles ur join roles r on r.id = ur.role_id where r.public_id = ?)", caller.getId(),
				com.kodicia.billing.roles.domain.SystemRoles.PLATFORM_SUPER_ADMIN);
		em.clear();
		caller = repository.findById(caller.getId()).orElseThrow();
	}

	@Test
	void theOnlyActiveSuperAdminCannotDeactivateOrBlockItself() throws Exception {
		callerIsTheOnlyActiveSuperAdmin();
		String self = BASE + "/" + caller.getPublicId();

		mvc.perform(post(self + "/deactivate")).andExpect(status().isConflict());
		mvc.perform(post(self + "/block")).andExpect(status().isConflict());

		em.clear();
		PlatformUser reloaded = repository.findByPublicId(caller.getPublicId()).orElseThrow();
		assertThat(reloaded.isActive()).isTrue();
		assertThat(reloaded.isBlocked()).isFalse();
		// Harmless self operations stay allowed (idempotent / names only).
		mvc.perform(post(self + "/activate")).andExpect(status().isOk());
		mvc.perform(post(self + "/unblock")).andExpect(status().isOk());
		mvc.perform(patch(self).contentType(MediaType.APPLICATION_JSON).content("{\"firstName\":\"Self\"}"))
				.andExpect(status().isOk());
		mvc.perform(get("/api/v1/tenants")).andExpect(status().isOk());
	}

	@Test
	void aSuperAdminMayDeactivateOrBlockItselfWhenAnotherActiveSuperAdminExists() throws Exception {
		callerIsTheOnlyActiveSuperAdmin();
		PlatformUser other = repository.saveAndFlush(PlatformUser.create("other-" + UUID.randomUUID() + "@kodicia.com", "HASH", "Oth", "Er"));
		String otherToken = admin.tokenFor(other); // gives it SUPER_ADMIN
		String self = BASE + "/" + caller.getPublicId();

		mvc.perform(post(self + "/deactivate")).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
		// the new last one is now protected, even from itself
		String otherSelf = BASE + "/" + other.getPublicId();
		mvc.perform(post(otherSelf + "/deactivate").header("Authorization", "Bearer " + otherToken)).andExpect(status().isConflict());
		mvc.perform(post(otherSelf + "/block").header("Authorization", "Bearer " + otherToken)).andExpect(status().isConflict());
	}

	@Test
	void theLastSuperAdminGuardIgnoresTheUrlSpelling() throws Exception {
		callerIsTheOnlyActiveSuperAdmin();
		String upper = BASE + "/" + caller.getPublicId().toString().toUpperCase();
		mvc.perform(post(upper + "/deactivate")).andExpect(status().isConflict());
		mvc.perform(post(upper + "/block")).andExpect(status().isConflict());
	}

	// ---------------- password change ----------------

	@Test
	void changePasswordReplacesTheHashAndTheOldPasswordStopsWorking() throws Exception {
		String email = uniqueEmail();
		JsonNode created = create(email, PASSWORD);
		String id = created.get("publicId").asString();
		String newPassword = "another-long-password-1";

		MvcResult r = mvc.perform(post(BASE + "/" + id + "/password").contentType(MediaType.APPLICATION_JSON)
				.content("{\"newPassword\":\"" + newPassword + "\"}")).andExpect(status().isNoContent()).andReturn();
		assertThat(r.getResponse().getContentAsString()).isEmpty();

		assertThat(loginStatus(email, PASSWORD)).isEqualTo(401);
		assertThat(loginStatus(email, newPassword)).isEqualTo(200);
		em.clear();
		PlatformUser stored = repository.findByPublicId(UUID.fromString(id)).orElseThrow();
		assertThat(stored.getPasswordHash()).startsWith("$2").doesNotContain(newPassword);
	}

	@Test
	void changePasswordEnforcesThePolicyAndNeverEchoesIt() throws Exception {
		JsonNode created = create(uniqueEmail(), PASSWORD);
		String url = BASE + "/" + created.get("publicId").asString() + "/password";
		for (String bad : new String[] { "{\"newPassword\":\"short\"}", "{\"newPassword\":\"12345678901\"}",
				"{\"newPassword\":\"" + "a".repeat(73) + "\"}", "{\"newPassword\":\"" + "é".repeat(37) + "\"}",
				"{\"newPassword\":\"\"}", "{}", "{\"password\":\"another-long-password-1\"}", "not json" }) {
			MvcResult r = mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(bad))
					.andExpect(status().isBadRequest()).andReturn();
			assertThat(r.getResponse().getContentAsString()).doesNotContain("another-long-password-1");
		}
		assertThat(loginStatus(created.get("email").asString(), PASSWORD)).as("unchanged").isEqualTo(200);
		mvc.perform(post(BASE + "/" + UUID.randomUUID() + "/password").contentType(MediaType.APPLICATION_JSON)
				.content("{\"newPassword\":\"another-long-password-1\"}")).andExpect(status().isNotFound());
	}

	@Test
	void changingYourOwnPasswordIsAllowed() throws Exception {
		mvc.perform(post(BASE + "/" + caller.getPublicId() + "/password").contentType(MediaType.APPLICATION_JSON)
				.content("{\"newPassword\":\"" + AdminTokens.SEEDED_PASSWORD + "-2\"}")).andExpect(status().isNoContent());
	}

	// ---------------- authentication of the module itself ----------------

	@Test
	void theModuleRequiresAPlatformTokenOnEveryEndpoint() throws Exception {
		String id = UUID.randomUUID().toString();
		String tenantToken = "Bearer " + admin.tenantToken();
		String[][] calls = { { "GET", BASE }, { "GET", BASE + "/" + id }, { "POST", BASE },
				{ "PATCH", BASE + "/" + id }, { "POST", BASE + "/" + id + "/activate" },
				{ "POST", BASE + "/" + id + "/deactivate" }, { "POST", BASE + "/" + id + "/block" },
				{ "POST", BASE + "/" + id + "/unblock" }, { "POST", BASE + "/" + id + "/password" } };
		for (String[] c : calls) {
			var anonymous = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
					.request(org.springframework.http.HttpMethod.valueOf(c[0]), c[1])
					.header("Authorization", "Bearer garbage");
			mvc.perform(anonymous).andExpect(status().isUnauthorized()).andExpect(header().string("WWW-Authenticate", "Bearer"));
			var tenant = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
					.request(org.springframework.http.HttpMethod.valueOf(c[0]), c[1]).header("Authorization", tenantToken);
			mvc.perform(tenant).andExpect(status().isForbidden());
		}
	}
}
