package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.login.AuthenticatedPrincipal;
import com.kodicia.billing.login.LoginKind;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.service.RoleAssignmentService;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.transactions.domain.RefundReason;
import com.kodicia.billing.transactions.domain.RequesterKind;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.repository.UserRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The tenant portal refund endpoints (T1 of tenant-portal-v1): the permission per operation, the SAME refund rules as the
 * merchant and staff APIs (they are {@code RefundService}), tenant isolation, idempotency scoped to the tenant USER (and kept
 * apart from API keys and platform users that happen to share the same numeric id), and what staff see of the new requester
 * kind. Reuses the refund test context (no new Spring context); H2 here, PostgreSQL in the Pg subclass.
 */
public class TenantRefundApiTest extends RefundTestSupport {

	static final String PORTAL = "/api/v1/tenant";
	static final String DENIED = "The required permission is missing.";
	static final String FULL = "{\"reasonCode\":\"CUSTOMER_REQUEST\"}";
	static final List<String> FIELDS = List.of("publicId", "transactionId", "amount", "currency", "status", "reasonCode",
			"failureCode", "createdAt", "updatedAt");

	@Autowired
	UserRepository tenantUsers;
	@Autowired
	AccessTokenService accessTokens;
	@Autowired
	RoleAssignmentService assignments;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	PlatformUserRepository platformUsers;

	private final ObjectMapper json = new ObjectMapper();

	private User user(Tenant tenant, UUID... roles) {
		User user = tenantUsers.saveAndFlush(User.create(tenant.getId(), "tu-" + UUID.randomUUID() + "@acme.test",
				encoder.encode("a-long-password-123"), "Tina", "User", null, null));
		for (UUID role : roles) {
			assignments.assignTenantUserRole(user.getId(), role);
		}
		return user;
	}

	private String bearer(User user, Tenant tenant) {
		return "Bearer " + accessTokens
				.issue(new AuthenticatedPrincipal(LoginKind.TENANT, user.getPublicId(), tenant.getPublicId())).token();
	}

	private MockHttpServletRequestBuilder postRequest(String auth, UUID transaction, String body, String idempotencyKey) {
		MockHttpServletRequestBuilder request = post(PORTAL + "/transactions/" + transaction + "/refunds")
				.header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body);
		return idempotencyKey == null ? request : request.header("Idempotency-Key", idempotencyKey);
	}

	private ResultActions refund(String auth, UUID transaction, String body) throws Exception {
		return mvc.perform(postRequest(auth, transaction, body, null));
	}

	private ResultActions listOf(String auth, UUID transaction) throws Exception {
		return mvc.perform(get(PORTAL + "/transactions/" + transaction + "/refunds").header("Authorization", auth));
	}

	private ResultActions one(String auth, Object publicId) throws Exception {
		return mvc.perform(get(PORTAL + "/refunds/" + publicId).header("Authorization", auth));
	}

	private JsonNode body(ResultActions actions) throws Exception {
		return json.readTree(actions.andReturn().getResponse().getContentAsString());
	}

	private static List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	// ---------------------------------------------------------------------------------------------- create and read

	@Test
	void anOwnerRequestsARefundGets202AndTheJobCompletesItAndEveryReadSeesIt() throws Exception {
		Merchant m = bankPayMerchant();
		User owner = user(m.tenant(), SystemRoles.TENANT_OWNER);
		String auth = bearer(owner, m.tenant());
		Transaction t = approved(m, "25.00");

		MvcResult created = refund(auth, t.getPublicId(), "{\"amount\":10.00,\"reasonCode\":\"DUPLICATE\"}")
				.andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("REQUESTED"))
				.andExpect(jsonPath("$.amount").value(10.0)).andExpect(jsonPath("$.currency").value("USD"))
				.andExpect(jsonPath("$.reasonCode").value("DUPLICATE"))
				.andExpect(jsonPath("$.transactionId").value(t.getPublicId().toString())).andReturn();
		JsonNode resource = json.readTree(created.getResponse().getContentAsString());
		assertThat(names(resource)).containsExactlyInAnyOrderElementsOf(FIELDS);
		String raw = created.getResponse().getContentAsString();
		assertThat(raw).doesNotContain("requestedBy").doesNotContain("tenantId").doesNotContain("idempotency")
				.doesNotContain(owner.getPublicId().toString());
		// who asked is recorded as the tenant USER, by its internal id, never as an API key or a platform user
		assertThat(jdbc.queryForMap("select requested_by_kind, requested_by_id from refunds where public_id = ?",
				UUID.fromString(resource.get("publicId").asString())))
				.containsEntry("REQUESTED_BY_KIND", "TENANT_USER").containsEntry("REQUESTED_BY_ID", owner.getId());

		drain();

		one(auth, resource.get("publicId").asString()).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("COMPLETED"));
		JsonNode listed = body(listOf(auth, t.getPublicId()));
		assertThat(listed).hasSize(1);
		assertThat(listed.get(0).get("publicId").asString()).isEqualTo(resource.get("publicId").asString());
		assertThat(refundedAmountOf(t)).isEqualByComparingTo("10.00");
	}

	@Test
	void theSameRefundRulesApplyAsOnTheOtherApis() throws Exception {
		Merchant m = bankPayMerchant();
		String auth = bearer(user(m.tenant(), SystemRoles.TENANT_FINANCE), m.tenant());
		Transaction t = approved(m, "30.00");

		refund(auth, t.getPublicId(), "{\"amount\":0,\"reasonCode\":\"OTHER\"}").andExpect(status().isUnprocessableEntity());
		refund(auth, t.getPublicId(), "{\"amount\":1.234,\"reasonCode\":\"OTHER\"}").andExpect(status().isUnprocessableEntity());
		refund(auth, t.getPublicId(), "{\"amount\":1.00}").andExpect(status().isBadRequest());
		mvc.perform(postRequest(auth, t.getPublicId(), "{\"reasonCode\":\"OTHER\"}", "bad key!")).andExpect(status().isBadRequest());
		refund(auth, t.getPublicId(), "{\"amount\":31.00,\"reasonCode\":\"OTHER\"}").andExpect(status().isConflict());
		assertThat(refundRepository.findAll()).isEmpty();
	}

	// ---------------------------------------------------------------------------------------------- permissions

	@Test
	void aViewerReadsButCannotRequestAndAUserWithoutRolesCanDoNothing() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		String owner = bearer(user(m.tenant(), SystemRoles.TENANT_OWNER), m.tenant());
		String refundId = body(refund(owner, t.getPublicId(), FULL)).get("publicId").asString();

		String viewer = bearer(user(m.tenant(), SystemRoles.TENANT_VIEWER), m.tenant());
		refund(viewer, t.getPublicId(), FULL).andExpect(status().isForbidden()).andExpect(jsonPath("$.detail").value(DENIED))
				.andExpect(jsonPath("$.requiredPermission").value("refunds:write"));
		listOf(viewer, t.getPublicId()).andExpect(status().isOk());
		one(viewer, refundId).andExpect(status().isOk());

		String nobody = bearer(user(m.tenant()), m.tenant());
		refund(nobody, t.getPublicId(), FULL).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("refunds:write"));
		listOf(nobody, t.getPublicId()).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("refunds:read"));
		one(nobody, refundId).andExpect(status().isForbidden()).andExpect(jsonPath("$.requiredPermission").value("refunds:read"));
		assertThat(refundRepository.findAll()).hasSize(1);
	}

	@Test
	void noTokenAndAPlatformTokenAreRefused() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		mvc.perform(post(PORTAL + "/transactions/" + t.getPublicId() + "/refunds").contentType(MediaType.APPLICATION_JSON)
				.content(FULL)).andExpect(status().isUnauthorized());
		String platform = new AdminTokens(platformUsers, accessTokens, encoder, assignments).bearer();
		refund(platform, t.getPublicId(), FULL).andExpect(status().isForbidden());
		assertThat(refundRepository.findAll()).isEmpty();
	}

	// ---------------------------------------------------------------------------------------------- isolation

	@Test
	void anotherTenantsTransactionAndRefundAre404LikeAMissingOne() throws Exception {
		Merchant a = bankPayMerchant();
		Merchant b = bankPayMerchant();
		Transaction ofA = approved(a, "25.00");
		String ownerA = bearer(user(a.tenant(), SystemRoles.TENANT_OWNER), a.tenant());
		String ownerB = bearer(user(b.tenant(), SystemRoles.TENANT_OWNER), b.tenant());
		String refundOfA = body(refund(ownerA, ofA.getPublicId(), FULL)).get("publicId").asString();

		refund(ownerB, ofA.getPublicId(), FULL).andExpect(status().isNotFound());
		listOf(ownerB, ofA.getPublicId()).andExpect(status().isNotFound());
		one(ownerB, refundOfA).andExpect(status().isNotFound());
		one(ownerB, UUID.randomUUID()).andExpect(status().isNotFound());
		assertThat(refundRepository.findAll()).hasSize(1);
	}

	// ---------------------------------------------------------------------------------------------- idempotency

	@Test
	void theSameKeyAndBodyReplaysAndTheKeyIsPerTenantUser() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "30.00");
		String first = bearer(user(m.tenant(), SystemRoles.TENANT_OWNER), m.tenant());
		String second = bearer(user(m.tenant(), SystemRoles.TENANT_OWNER), m.tenant());
		String body = "{\"amount\":5.00,\"reasonCode\":\"OTHER\"}";

		JsonNode original = json.readTree(mvc.perform(postRequest(first, t.getPublicId(), body, "k-1"))
				.andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
		MvcResult replay = mvc.perform(postRequest(first, t.getPublicId(), body, "k-1")).andExpect(status().isAccepted())
				.andReturn();
		assertThat(json.readTree(replay.getResponse().getContentAsString())).isEqualTo(original);
		assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
		assertThat(refundRepository.findAll()).hasSize(1);

		mvc.perform(postRequest(first, t.getPublicId(), "{\"amount\":6.00,\"reasonCode\":\"OTHER\"}", "k-1"))
				.andExpect(status().isUnprocessableEntity());
		// another user of the same tenant may use the same string for its own, independent refund
		MvcResult other = mvc.perform(postRequest(second, t.getPublicId(), body, "k-1")).andExpect(status().isAccepted())
				.andReturn();
		assertThat(other.getResponse().getHeader("Idempotent-Replayed")).isNull();
		assertThat(refundRepository.findAll()).hasSize(2);
	}

	@Test
	void aTenantUserIdThatEqualsAnApiKeyOrPlatformUserIdNeverReplaysTheirRefunds() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "30.00");
		User tenantUser = user(m.tenant(), SystemRoles.TENANT_OWNER);
		String auth = bearer(tenantUser, m.tenant());
		// An API key refund and a platform user refund whose requester ids are the tenant user's id, with the SAME key and body.
		for (RequesterKind other : new RequesterKind[] { RequesterKind.API_KEY, RequesterKind.PLATFORM_USER }) {
			refunds.create(new com.kodicia.billing.transactions.service.RefundService.CreateRefund(
					other == RequesterKind.API_KEY ? m.tenant().getId() : null, t.getPublicId(), new BigDecimal("5.00"),
					RefundReason.OTHER, other, tenantUser.getId(), "shared-key"));
		}
		assertThat(refundRepository.findAll()).hasSize(2);

		MvcResult mine = mvc.perform(postRequest(auth, t.getPublicId(), "{\"amount\":5.00,\"reasonCode\":\"OTHER\"}", "shared-key"))
				.andExpect(status().isAccepted()).andReturn();

		assertThat(mine.getResponse().getHeader("Idempotent-Replayed")).isNull();
		assertThat(refundRepository.findAll()).hasSize(3);
		assertThat(jdbc.queryForList("select requested_by_kind from refunds where requested_by_id = ? order by requested_by_kind",
				String.class, tenantUser.getId())).containsExactly("API_KEY", "PLATFORM_USER", "TENANT_USER");
	}

	// ---------------------------------------------------------------------------------------------- what staff see

	@Test
	void staffSeeTheKindTenantUserAndNeverWhichUser() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		User owner = user(m.tenant(), SystemRoles.TENANT_OWNER);
		String refundId = body(refund(bearer(owner, m.tenant()), t.getPublicId(), FULL)).get("publicId").asString();
		String admin = new AdminTokens(platformUsers, accessTokens, encoder, assignments).bearer();

		MvcResult result = mvc.perform(get("/api/v1/admin/refunds/" + refundId).header("Authorization", admin))
				.andExpect(status().isOk()).andExpect(jsonPath("$.requestedByKind").value("TENANT_USER")).andReturn();
		assertThat(result.getResponse().getContentAsString()).doesNotContain(owner.getPublicId().toString())
				.doesNotContain(owner.getEmail());
		mvc.perform(get("/api/v1/admin/refunds?status=REQUESTED").header("Authorization", admin)).andExpect(status().isOk())
				.andExpect(jsonPath("$.content[0].requestedByKind").value("TENANT_USER"));
	}
}
