package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.login.TestJwts;
import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoleDef;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.service.RoleService;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.users.domain.User;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The tenant portal v0 end to end on the real stack: authentication, permissions, tenant isolation both ways, what the
 * bodies may and may not contain, and the effect of a role change on the very next request. Same Spring context as every
 * other {@link TransactionsTestSupport}; the PostgreSQL group runs it again through {@code PgTenantPortalHttpTest}.
 */
public class TenantPortalHttpTest extends TenantPortalTestSupport {

	private static final String DENIED = "The required permission is missing.";
	private static final String UNAUTHORIZED = "Missing or invalid access token.";

	@Autowired
	RoleService roleService;
	@Autowired
	PermissionCatalog catalog;

	private final ObjectMapper json = new ObjectMapper();

	private ResultActions as(String bearer, String uri) throws Exception {
		return mvc.perform(get(uri).header("Authorization", bearer));
	}

	private String body(ResultActions result) throws Exception {
		return result.andReturn().getResponse().getContentAsString();
	}

	private Set<String> codesOf(UUID systemRole) {
		SystemRoleDef def = catalog.systemRoles().stream().filter(r -> r.publicId().equals(systemRole)).findFirst().orElseThrow();
		return catalog.codesGrantedTo(def);
	}

	// ---------------------------------------------------------------------------------------------- /me

	@Test
	void meShowsTheProfileTheRolesAndTheEffectivePermissionsAndNothingInternal() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);

		ResultActions result = as(bearerOf(user, acme.tenant()), PORTAL + "/me").andExpect(status().isOk())
				.andExpect(jsonPath("$.publicId").value(user.getPublicId().toString()))
				.andExpect(jsonPath("$.email").value(user.getEmail())).andExpect(jsonPath("$.firstName").value("Tina"))
				.andExpect(jsonPath("$.lastName").value("User"))
				.andExpect(jsonPath("$.tenant.publicId").value(acme.tenant().getPublicId().toString()))
				.andExpect(jsonPath("$.tenant.name").value(acme.tenant().getName()))
				.andExpect(jsonPath("$.roles[0]").value("VIEWER"));
		JsonNode node = json.readTree(body(result));
		Set<String> permissions = new TreeSet<>();
		node.get("permissions").forEach(p -> permissions.add(p.asString()));
		assertThat(permissions).isEqualTo(new TreeSet<>(codesOf(SystemRoles.TENANT_VIEWER)));
		assertThat(node.get("permissions")).isNotEmpty();
		String raw = body(result);
		assertThat(raw).doesNotContain("passwordHash").doesNotContain("password").doesNotContain("$2a$").doesNotContain("\"id\"")
				.doesNotContain("tenantId").doesNotContain("\"version\"").doesNotContain("userId");
		assertThat(node.propertyNames()).containsExactlyInAnyOrder("publicId", "email", "firstName", "lastName", "phone",
				"profilePhotoUrl", "tenant", "roles", "permissions");
		assertThat(node.get("tenant").propertyNames()).containsExactlyInAnyOrder("publicId", "name");
	}

	@Test
	void aUserWithNoRolesGetsMeButEveryPermissionedEndpointIs403WithItsCode() throws Exception {
		Account acme = account();
		User nobody = tenantUser(acme.tenant());
		String auth = bearerOf(nobody, acme.tenant());

		as(auth, PORTAL + "/me").andExpect(status().isOk()).andExpect(jsonPath("$.roles").isEmpty())
				.andExpect(jsonPath("$.permissions").isEmpty());
		as(auth, PORTAL + "/transactions").andExpect(status().isForbidden())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value(DENIED)).andExpect(jsonPath("$.requiredPermission").value("transactions:read"));
		as(auth, PORTAL + "/transactions/" + UUID.randomUUID()).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("transactions:read"));
		as(auth, PORTAL + "/transactions/" + UUID.randomUUID() + "/events").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("transactions:read"));
		as(auth, PORTAL + "/reports/summary").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("reports:read"));
	}

	@Test
	void theBodyOf403HasExactlyTheShapeOfTheAdminOne() throws Exception {
		Account acme = account();
		String auth = bearerOf(tenantUser(acme.tenant()), acme.tenant());

		JsonNode node = json.readTree(body(as(auth, PORTAL + "/transactions")));

		assertThat(node.propertyNames()).containsExactlyInAnyOrder("type", "title", "status", "detail", "instance",
				"requiredPermission");
		assertThat(node.get("title").asString()).isEqualTo("Forbidden");
		assertThat(node.get("instance").asString()).isEqualTo(PORTAL + "/transactions");
	}

	// ---------------------------------------------------------------------------------------------- transactions

	@Test
	void aUserCreatedWithNoRoleIdsGetsViewerAndReadsItsOwnTransactionsThroughThePortal() throws Exception {
		Account acme = account();
		Transaction tx = transaction(acme, "order-1", "10.00", TransactionStatus.APPROVED);
		// the real creation endpoint of the staff API applies the default role
		mvc.perform(post("/api/v1/tenants/" + acme.tenant().getPublicId() + "/users").header("Authorization", adminBearer())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"fresh-" + UUID.randomUUID() + "@acme.test\",\"password\":\"a-long-password-123\","
						+ "\"firstName\":\"Fre\",\"lastName\":\"Sh\"}"))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.roles[0]").value("VIEWER"));
		User fresh = tenantUsers.findAll().stream().filter(u -> u.getEmail().startsWith("fresh-")).findFirst().orElseThrow();

		as(bearerOf(fresh, acme.tenant()), PORTAL + "/transactions").andExpect(status().isOk())
				.andExpect(jsonPath("$.content[0].publicId").value(tx.getPublicId().toString()))
				.andExpect(jsonPath("$.totalElements").value(1));
	}

	@Test
	void everySystemRoleGetsWhatItsSetSaysOnEveryPortalEndpoint() throws Exception {
		Account acme = account();
		Transaction tx = transaction(acme, "order-1", "10.00", TransactionStatus.APPROVED);
		for (UUID role : List.of(SystemRoles.TENANT_OWNER, SystemRoles.TENANT_ADMIN, SystemRoles.TENANT_FINANCE,
				SystemRoles.TENANT_VIEWER)) {
			String auth = bearerOf(tenantUser(acme.tenant(), role), acme.tenant());
			Set<String> held = codesOf(role);
			for (String uri : List.of(PORTAL + "/transactions", PORTAL + "/transactions/" + tx.getPublicId(),
					PORTAL + "/transactions/" + tx.getPublicId() + "/events", PORTAL + "/reports/summary")) {
				String needed = uri.contains("/reports/") ? "reports:read" : "transactions:read";
				int code = as(auth, uri).andReturn().getResponse().getStatus();
				assertThat(code).as(role + " " + uri).isEqualTo(held.contains(needed) ? 200 : 403);
			}
			as(auth, PORTAL + "/me").andExpect(status().isOk());
		}
	}

	@Test
	void theListIsPagedFilteredAndScopedToTheTokensTenant() throws Exception {
		Account a = account();
		Account b = account();
		Transaction a1 = transaction(a, "a-1", "10.00", TransactionStatus.APPROVED);
		transaction(a, "a-2", "5.00", TransactionStatus.DECLINED);
		Transaction b1 = transaction(b, "b-1", "99.00", TransactionStatus.APPROVED);
		String authA = bearerOf(tenantUser(a.tenant(), SystemRoles.TENANT_VIEWER), a.tenant());
		String authB = bearerOf(tenantUser(b.tenant(), SystemRoles.TENANT_VIEWER), b.tenant());

		as(authA, PORTAL + "/transactions").andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2));
		as(authA, PORTAL + "/transactions?status=APPROVED").andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.content[0].publicId").value(a1.getPublicId().toString()));
		as(authA, PORTAL + "/transactions?size=1&page=1").andExpect(jsonPath("$.content.length()").value(1))
				.andExpect(jsonPath("$.totalPages").value(2));
		as(authA, PORTAL + "/transactions?externalId=b-1").andExpect(jsonPath("$.totalElements").value(0));
		as(authB, PORTAL + "/transactions").andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.content[0].publicId").value(b1.getPublicId().toString()));
		assertThat(body(as(authA, PORTAL + "/transactions"))).doesNotContain(b1.getPublicId().toString()).doesNotContain("b-1");
	}

	@Test
	void aTenantIdInTheQueryOrTheBodyNeverChangesTheScope() throws Exception {
		Account a = account();
		Account b = account();
		transaction(b, "b-1", "99.00", TransactionStatus.APPROVED);
		String authA = bearerOf(tenantUser(a.tenant(), SystemRoles.TENANT_VIEWER), a.tenant());

		as(authA, PORTAL + "/transactions?tenantId=" + b.tenant().getId() + "&tenantPublicId=" + b.tenant().getPublicId())
				.andExpect(jsonPath("$.totalElements").value(0));
		as(authA, PORTAL + "/reports/summary?tenantPublicId=" + b.tenant().getPublicId())
				.andExpect(jsonPath("$.totalCount").value(0));
		mvc.perform(get(PORTAL + "/transactions").header("Authorization", authA).header("X-Tenant-Id", b.tenant().getPublicId().toString()))
				.andExpect(jsonPath("$.totalElements").value(0));
	}

	@Test
	void theDetailAndTheEventsOfAnotherTenantsTransactionAre404WithTheBodyOfAMissingOne() throws Exception {
		Account a = account();
		Account b = account();
		Transaction own = transaction(a, "a-1", "10.00", TransactionStatus.APPROVED);
		Transaction foreign = transaction(b, "b-1", "99.00", TransactionStatus.APPROVED);
		String authA = bearerOf(tenantUser(a.tenant(), SystemRoles.TENANT_VIEWER), a.tenant());
		String authB = bearerOf(tenantUser(b.tenant(), SystemRoles.TENANT_VIEWER), b.tenant());

		as(authA, PORTAL + "/transactions/" + own.getPublicId()).andExpect(status().isOk())
				.andExpect(jsonPath("$.publicId").value(own.getPublicId().toString()))
				.andExpect(jsonPath("$.externalId").value("a-1")).andExpect(jsonPath("$.status").value("APPROVED"));
		as(authA, PORTAL + "/transactions/" + own.getPublicId() + "/events").andExpect(status().isOk())
				.andExpect(jsonPath("$.transactionId").value(own.getPublicId().toString()));

		UUID missing = UUID.randomUUID();
		for (String suffix : List.of("", "/events")) {
			String foreignBody = body(as(authA, PORTAL + "/transactions/" + foreign.getPublicId() + suffix).andExpect(status().isNotFound()));
			String missingBody = body(as(authA, PORTAL + "/transactions/" + missing + suffix).andExpect(status().isNotFound()));
			assertThat(foreignBody.replace(foreign.getPublicId().toString(), "X")).isEqualTo(missingBody.replace(missing.toString(), "X"));
		}
		// and the other way round
		as(authB, PORTAL + "/transactions/" + own.getPublicId()).andExpect(status().isNotFound());
		as(authB, PORTAL + "/transactions/" + own.getPublicId() + "/events").andExpect(status().isNotFound());
		as(authB, PORTAL + "/transactions/" + foreign.getPublicId()).andExpect(status().isOk());
	}

	@Test
	void theSummaryIsScopedToTheTokensTenantBothWays() throws Exception {
		Account a = account();
		Account b = account();
		transaction(a, "a-1", "10.00", TransactionStatus.APPROVED);
		transaction(a, "a-2", "20.00", TransactionStatus.APPROVED);
		transaction(b, "b-1", "99.00", TransactionStatus.APPROVED);
		String authA = bearerOf(tenantUser(a.tenant(), SystemRoles.TENANT_VIEWER), a.tenant());
		String authB = bearerOf(tenantUser(b.tenant(), SystemRoles.TENANT_VIEWER), b.tenant());

		as(authA, PORTAL + "/reports/summary").andExpect(status().isOk()).andExpect(jsonPath("$.approved.count").value(2))
				.andExpect(jsonPath("$.approvedAmount").value(30.0));
		as(authB, PORTAL + "/reports/summary").andExpect(jsonPath("$.approved.count").value(1))
				.andExpect(jsonPath("$.approvedAmount").value(99.0));
		as(authA, PORTAL + "/reports/summary?from=2030-01-01T00:00:00Z&to=2030-02-01T00:00:00Z")
				.andExpect(jsonPath("$.totalCount").value(0));
		as(authA, PORTAL + "/reports/summary?from=2030-02-01T00:00:00Z&to=2030-01-01T00:00:00Z").andExpect(status().isBadRequest());
	}

	@Test
	void noBodyCarriesAnInternalIdASecretOrAGatewayCredential() throws Exception {
		Account acme = account();
		Transaction tx = transaction(acme, "order-1", "10.00", TransactionStatus.APPROVED);
		String auth = bearerOf(tenantUser(acme.tenant(), SystemRoles.TENANT_OWNER), acme.tenant());
		for (String uri : List.of(PORTAL + "/me", PORTAL + "/transactions", PORTAL + "/transactions/" + tx.getPublicId(),
				PORTAL + "/transactions/" + tx.getPublicId() + "/events", PORTAL + "/reports/summary")) {
			String raw = body(as(auth, uri).andExpect(status().isOk()));
			assertThat(raw).as(uri).doesNotContain("gw-secret").doesNotContain("credentials").doesNotContain("\"id\"")
					.doesNotContain("tenantId").doesNotContain("passwordHash").doesNotContain("apiKey").doesNotContain("Encrypted");
			assertThat(raw).as(uri).doesNotContain("\"" + tx.getId() + "\"").doesNotContain("\"tenantId\":" + acme.tenant().getId());
		}
	}

	// ---------------------------------------------------------------------------------------------- roles take effect at once

	@Test
	void aRoleChangeTakesEffectOnTheNextRequestWithTheSameToken() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant());
		String auth = bearerOf(user, acme.tenant());

		as(auth, PORTAL + "/transactions").andExpect(status().isForbidden());
		roleAssignments.assignTenantUserRole(user.getId(), SystemRoles.TENANT_VIEWER);
		as(auth, PORTAL + "/transactions").andExpect(status().isOk());
		as(auth, PORTAL + "/me").andExpect(jsonPath("$.roles[0]").value("VIEWER"));
		roleAssignments.unassignTenantUserRole(user.getId(), SystemRoles.TENANT_VIEWER);
		as(auth, PORTAL + "/transactions").andExpect(status().isForbidden());
		as(auth, PORTAL + "/me").andExpect(status().isOk()).andExpect(jsonPath("$.permissions").isEmpty());
	}

	@Test
	void aCustomRoleWithFewerPermissionsGets403WhereItLacksOneAndEditingItAppliesNext() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant());
		Role reportsOnly = roleService.createCustomRole(PermissionScope.TENANT, acme.tenant().getId(), "reports-only-" + UUID.randomUUID(),
				null, Set.of("reports:read"));
		roleAssignments.assignTenantUserRole(user.getId(), reportsOnly.publicId());
		String auth = bearerOf(user, acme.tenant());

		as(auth, PORTAL + "/reports/summary").andExpect(status().isOk());
		as(auth, PORTAL + "/transactions").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("transactions:read"));

		roleService.updateCustomRole(reportsOnly.publicId(), reportsOnly.name(), null, Set.of("transactions:read"));
		as(auth, PORTAL + "/transactions").andExpect(status().isOk());
		as(auth, PORTAL + "/reports/summary").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("reports:read"));
	}

	@Test
	void anInactivePermissionCodeIsNotGranted() throws Exception {
		Account acme = account();
		String auth = bearerOf(tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER), acme.tenant());
		as(auth, PORTAL + "/transactions").andExpect(status().isOk());

		jdbc.update("update permissions set active = false where code = 'transactions:read' and scope = 'TENANT'");

		as(auth, PORTAL + "/transactions").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("transactions:read"));
		as(auth, PORTAL + "/reports/summary").andExpect(status().isOk());
	}

	// ---------------------------------------------------------------------------------------------- authentication

	private void assertUnauthorized(ResultActions r) throws Exception {
		r.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.detail").value(UNAUTHORIZED))
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
	}

	@Test
	void noTokenAndForgedTokensAreTheSameGeneric401() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		Instant now = Instant.now();
		String expectedBody = body(mvc.perform(get(PORTAL + "/me")).andExpect(status().isUnauthorized()));

		java.util.Map<String, Object> claims = TestJwts.tenantClaims(user.getPublicId(), acme.tenant().getPublicId(), now);
		java.util.Map<String, Object> expired = TestJwts.tenantClaims(user.getPublicId(), acme.tenant().getPublicId(), now.minusSeconds(7200));
		java.util.Map<String, Object> wrongKind = TestJwts.tenantClaims(user.getPublicId(), acme.tenant().getPublicId(), now);
		wrongKind.put("kind", "superuser");
		List<String> forged = List.of(TestJwts.hs256(claims, TestJwts.OTHER_SECRET), TestJwts.hs256(expired, TestJwts.TEST_SECRET),
				TestJwts.hs256(wrongKind, TestJwts.TEST_SECRET), TestJwts.unsecured("none", claims), "x.y.z", "garbage");
		for (String token : forged) {
			ResultActions r = mvc.perform(get(PORTAL + "/me").header("Authorization", "Bearer " + token));
			assertUnauthorized(r);
			assertThat(body(r)).isEqualTo(expectedBody);
		}
		for (String header : List.of("", "Bearer", "Bearer ", "Basic abc", "Token abc")) {
			assertUnauthorized(mvc.perform(get(PORTAL + "/me").header("Authorization", header)));
		}
		// the very same claims signed with the right key are accepted: each rejection above had one cause
		as("Bearer " + TestJwts.hs256(claims, TestJwts.TEST_SECRET), PORTAL + "/me").andExpect(status().isOk());
	}

	@Test
	void everyMethodClassWithoutATokenIs401() throws Exception {
		for (String uri : List.of(PORTAL + "/me", PORTAL + "/transactions", PORTAL + "/reports/summary", PORTAL + "/anything")) {
			for (MockHttpServletRequestBuilder request : List.of(get(uri), post(uri), put(uri), patch(uri), delete(uri), head(uri),
					options(uri))) {
				assertThat(mvc.perform(request).andReturn().getResponse().getStatus()).as(uri).isEqualTo(401);
			}
		}
	}

	@Test
	void aPlatformTokenOnThePortalIs403AndATenantTokenOnTheAdminPrefixesStays403() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_OWNER);
		mvc.perform(get(PORTAL + "/me").header("Authorization", adminBearer())).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value("This endpoint requires a tenant access token."))
				.andExpect(jsonPath("$.requiredPermission").doesNotExist());
		for (String admin : List.of("/api/v1/tenants", "/api/v1/gateways", "/api/v1/platform-users", "/api/v1/admin/ops/audit")) {
			as(bearerOf(user, acme.tenant()), admin).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.detail").value("This endpoint requires a platform access token."));
		}
	}

	@Test
	void aTenantTokenDoesNotOpenTheMerchantApi() throws Exception {
		Account acme = account();
		as(bearerOf(tenantUser(acme.tenant(), SystemRoles.TENANT_OWNER), acme.tenant()), "/api/v1/merchant/transactions")
				.andExpect(status().isUnauthorized());
	}

	@Test
	void theStateOfTheUserAndOfItsTenantIsCheckedOnEveryRequest() throws Exception {
		Account acme = account();
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		String auth = bearerOf(user, acme.tenant());
		String expected = body(mvc.perform(get(PORTAL + "/me")));
		as(auth, PORTAL + "/me").andExpect(status().isOk());

		user.deactivate();
		tenantUsers.saveAndFlush(user);
		assertThat(body(as(auth, PORTAL + "/me").andExpect(status().isUnauthorized()))).isEqualTo(expected);
		user.activate();
		tenantUsers.saveAndFlush(user);
		as(auth, PORTAL + "/me").andExpect(status().isOk());

		user.block();
		tenantUsers.saveAndFlush(user);
		assertUnauthorized(as(auth, PORTAL + "/me"));
		user.unblock();
		tenantUsers.saveAndFlush(user);
		as(auth, PORTAL + "/me").andExpect(status().isOk());

		Tenant tenant = tenants.findById(acme.tenant().getId()).orElseThrow();
		tenant.deactivate();
		tenants.saveAndFlush(tenant);
		assertUnauthorized(as(auth, PORTAL + "/me"));
		tenant.activate();
		tenants.saveAndFlush(tenant);
		as(auth, PORTAL + "/me").andExpect(status().isOk());

		tenant.block();
		tenants.saveAndFlush(tenant);
		assertUnauthorized(as(auth, PORTAL + "/me"));
		tenant.unblock();
		tenants.saveAndFlush(tenant);
		as(auth, PORTAL + "/me").andExpect(status().isOk());

		tenantUsers.delete(user);
		tenantUsers.flush();
		assertUnauthorized(as(auth, PORTAL + "/me"));
	}

	@Test
	void aTokenWhoseTenantClaimIsNotTheUsersTenantIs401() throws Exception {
		Account a = account();
		Account b = account();
		User user = tenantUser(a.tenant(), SystemRoles.TENANT_OWNER);
		// a genuine signature, but the claim names ANOTHER tenant: never served with that tenant's data
		String crossed = "Bearer " + TestJwts.hs256(TestJwts.tenantClaims(user.getPublicId(), b.tenant().getPublicId(), Instant.now()),
				TestJwts.TEST_SECRET);
		assertUnauthorized(as(crossed, PORTAL + "/me"));
		assertUnauthorized(as(crossed, PORTAL + "/transactions"));
		// and a token of an unknown user and tenant
		String unknown = "Bearer " + TestJwts.hs256(TestJwts.tenantClaims(UUID.randomUUID(), UUID.randomUUID(), Instant.now()),
				TestJwts.TEST_SECRET);
		assertUnauthorized(as(unknown, PORTAL + "/me"));
	}

	@Test
	void theTenantPrefixDoesNotSwallowTheAdminTenantsPrefixAndViceVersa() throws Exception {
		Account acme = account();
		String tenantToken = bearerOf(tenantUser(acme.tenant(), SystemRoles.TENANT_OWNER), acme.tenant());
		// /api/v1/tenants is the ADMIN prefix: a tenant token is the platform filter's 403, not the tenant filter's answer
		as(tenantToken, "/api/v1/tenants").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value("This endpoint requires a platform access token."));
		// and a platform token on /api/v1/tenant/** is the tenant filter's 403
		mvc.perform(get(PORTAL + "/me").header("Authorization", adminBearer())).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value("This endpoint requires a tenant access token."));
		// no handler under either prefix: 404 once authenticated (the portal one is denied by default only when a handler exists)
		as(tenantToken, PORTAL + "/nothing-here").andExpect(status().isNotFound());
		mvc.perform(get("/api/v1/tenantsx/y").header("Authorization", adminBearer())).andExpect(status().isNotFound());
	}
}
