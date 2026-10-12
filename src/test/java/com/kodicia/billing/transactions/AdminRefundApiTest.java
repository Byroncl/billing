package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.service.RoleAssignmentService;
import com.kodicia.billing.roles.service.RoleService;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundRefusedException.Refusal;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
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
 * The staff refund API (T35b): permissions per system role and custom role, the refund resource with its staff fields, the SAME
 * service rules as the merchant API, idempotency per platform user, the audit row, the cross-tenant list (filters, whitelists,
 * constant statement count) and that no internal id, token or idempotency data leaves. Reuses the refund test context (no new
 * Spring context). H2 here, PostgreSQL in the Pg subclass; rolled back per test (the committed semantics are in
 * {@link AdminRefundCommittedTest}).
 */
public class AdminRefundApiTest extends RefundTestSupport {

	static final String ADMIN = "/api/v1/admin";
	static final String LIST = ADMIN + "/refunds";
	static final String DENIED = "The required permission is missing.";
	static final String FULL = "{\"reasonCode\":\"CUSTOMER_REQUEST\"}";
	static final List<String> FIELDS = List.of("publicId", "transactionId", "amount", "currency", "status", "reasonCode",
			"failureCode", "createdAt", "updatedAt", "tenantPublicId", "tenantName", "tenantSlug", "requestedByKind");

	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	AccessTokenService accessTokens;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	RoleAssignmentService assignments;
	@Autowired
	RoleService roleService;

	private final ObjectMapper json = new ObjectMapper();

	// ---------------------------------------------------------------------------------------------- helpers

	AdminTokens tokens() {
		return new AdminTokens(platformUsers, accessTokens, encoder, assignments);
	}

	PlatformUser staff(UUID... systemRoles) {
		PlatformUser user = platformUsers
				.saveAndFlush(PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com", "HASH", "Sta", "Ff"));
		for (UUID role : systemRoles) {
			assignments.assignPlatformRole(user.getId(), role);
		}
		return user;
	}

	String bearer(PlatformUser user) {
		return "Bearer " + tokens().plainTokenFor(user);
	}

	String superAdmin() {
		return bearer(staff(SystemRoles.PLATFORM_SUPER_ADMIN));
	}

	String withCustomRole(String... codes) {
		PlatformUser user = staff();
		Role role = roleService.createCustomRole(PermissionScope.PLATFORM, null, "refunds-" + UUID.randomUUID(), null,
				Set.of(codes));
		assignments.assignPlatformRole(user.getId(), role.publicId());
		return bearer(user);
	}

	MockHttpServletRequestBuilder postRequest(String auth, UUID transaction, String body, String idempotencyKey) {
		MockHttpServletRequestBuilder request = post(ADMIN + "/transactions/" + transaction + "/refunds")
				.header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content(body);
		return idempotencyKey == null ? request : request.header("Idempotency-Key", idempotencyKey);
	}

	ResultActions refund(String auth, UUID transaction, String body) throws Exception {
		return mvc.perform(postRequest(auth, transaction, body, null));
	}

	ResultActions list(String auth, String query) throws Exception {
		return mvc.perform(get(LIST + query).header("Authorization", auth));
	}

	ResultActions one(String auth, Object publicId) throws Exception {
		return mvc.perform(get(LIST + "/" + publicId).header("Authorization", auth));
	}

	JsonNode body(ResultActions actions) throws Exception {
		return json.readTree(actions.andReturn().getResponse().getContentAsString());
	}

	private static List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	long auditRows() {
		return jdbc.queryForObject("select count(*) from admin_audit_log", Long.class);
	}

	long refundRows() {
		return jdbc.queryForObject("select count(*) from refunds", Long.class);
	}

	// ---------------------------------------------------------------------------------------------- permissions

	@Test
	void aUserWithoutRolesIs403OnEveryOperationNamingTheMissingPermission() throws Exception {
		String auth = bearer(staff());
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "20.00");

		refund(auth, t.getPublicId(), FULL).andExpect(status().isForbidden()).andExpect(jsonPath("$.detail").value(DENIED))
				.andExpect(jsonPath("$.requiredPermission").value("refunds:write"));
		list(auth, "").andExpect(status().isForbidden()).andExpect(jsonPath("$.requiredPermission").value("refunds:read"));
		one(auth, UUID.randomUUID()).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("refunds:read"));
		assertThat(refundRows()).isZero();
		assertThat(auditRows()).as("a permission refusal is not an audited action").isZero();
	}

	@Test
	void theSystemRolesHoldTheDecidedGrants() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "100.00");
		record Case(UUID role, boolean read, boolean write) {
		}
		for (Case c : List.of(new Case(SystemRoles.PLATFORM_SUPER_ADMIN, true, true), new Case(SystemRoles.PLATFORM_FINANCE, true, true),
				new Case(SystemRoles.PLATFORM_SUPPORT, true, false), new Case(SystemRoles.PLATFORM_READ_ONLY, true, false))) {
			String auth = bearer(staff(c.role()));
			list(auth, "").andExpect(status().is(c.read() ? 200 : 403));
			refund(auth, t.getPublicId(), "{\"amount\":1.00,\"reasonCode\":\"OTHER\"}")
					.andExpect(status().is(c.write() ? 202 : 403));
		}
		assertThat(refundRows()).as("only SUPER_ADMIN and FINANCE could write").isEqualTo(2);
	}

	@Test
	void aCustomRoleWithOnlyReadCannotWriteAndOneWithOnlyWriteCannotRead() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "100.00");
		String reader = withCustomRole("refunds:read");
		String writer = withCustomRole("refunds:write");

		list(reader, "").andExpect(status().isOk());
		refund(reader, t.getPublicId(), FULL).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("refunds:write"));
		refund(writer, t.getPublicId(), "{\"amount\":1.00,\"reasonCode\":\"OTHER\"}").andExpect(status().isAccepted());
		list(writer, "").andExpect(status().isForbidden()).andExpect(jsonPath("$.requiredPermission").value("refunds:read"));
		one(writer, UUID.randomUUID()).andExpect(status().isForbidden());
	}

	@Test
	void aTenantTokenIs403WithoutAPermissionHintAndNoTokenIs401() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "20.00");
		String tenant = "Bearer " + tokens().tenantToken();

		refund(tenant, t.getPublicId(), FULL).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").doesNotExist());
		list(tenant, "").andExpect(status().isForbidden()).andExpect(jsonPath("$.requiredPermission").doesNotExist());
		one(tenant, UUID.randomUUID()).andExpect(status().isForbidden());
		mvc.perform(get(LIST)).andExpect(status().isUnauthorized());
		mvc.perform(post(ADMIN + "/transactions/" + t.getPublicId() + "/refunds").contentType(MediaType.APPLICATION_JSON)
				.content(FULL)).andExpect(status().isUnauthorized());
		// a merchant API key is not a platform credential either
		mvc.perform(get(LIST).header(KEY_HEADER, m.apiKey())).andExpect(status().isUnauthorized());
		assertThat(refundRows()).isZero();
	}

	@Test
	void lookAlikeAndCaseVariantsOfTheAdminPathsAreNeverServedToAUserWithoutThePermission() throws Exception {
		String auth = bearer(staff());
		UUID id = UUID.randomUUID();
		for (String path : List.of("/api/v1/admin-not/refunds", "/api/v1/adminx/refunds", "/api/v1/administrator/refunds/" + id,
				"/api/v1/admin/refundsx", "/api/v1/admin/transactions/" + id + "/refundsx")) {
			assertThat(mvc.perform(get(path).header("Authorization", auth)).andReturn().getResponse().getStatus())
					.as(path).isEqualTo(404);
		}
		for (String path : List.of("/API/V1/ADMIN/REFUNDS", "/api/v1/ADMIN/refunds", "/api/v1/admin/refunds/",
				"/api/v1/admin//refunds")) {
			int status = mvc.perform(get(path).header("Authorization", auth)).andReturn().getResponse().getStatus();
			assertThat(status / 100).as(path).isNotEqualTo(2);
		}
		Transaction t = approved(bankPayMerchant(), "20.00");
		int status = mvc.perform(post("/API/V1/ADMIN/TRANSACTIONS/" + t.getPublicId() + "/REFUNDS").header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON).content(FULL)).andReturn().getResponse().getStatus();
		assertThat(status / 100).isNotEqualTo(2);
		assertThat(refundRows()).isZero();
	}

	// ---------------------------------------------------------------------------------------------- creating

	@Test
	void aStaffRefundIs202WithTheMerchantResourcePlusTheTenantAndTheRequesterKind() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "25.00");
		PlatformUser actor = staff(SystemRoles.PLATFORM_FINANCE);

		MvcResult created = mvc.perform(postRequest(bearer(actor), t.getPublicId(), FULL, null)).andExpect(status().isAccepted())
				.andExpect(jsonPath("$.status").value("REQUESTED")).andExpect(jsonPath("$.amount").value(25.0))
				.andExpect(jsonPath("$.currency").value("USD")).andExpect(jsonPath("$.reasonCode").value("CUSTOMER_REQUEST"))
				.andExpect(jsonPath("$.transactionId").value(t.getPublicId().toString()))
				.andExpect(jsonPath("$.failureCode").value((Object) null))
				.andExpect(jsonPath("$.tenantPublicId").value(m.tenant().getPublicId().toString()))
				.andExpect(jsonPath("$.tenantName").value(m.tenant().getName()))
				.andExpect(jsonPath("$.tenantSlug").value(m.tenant().getSlug()))
				.andExpect(jsonPath("$.requestedByKind").value("PLATFORM_USER")).andReturn();
		JsonNode resource = json.readTree(created.getResponse().getContentAsString());
		assertThat(names(resource)).containsExactlyInAnyOrderElementsOf(FIELDS);
		assertThat(created.getResponse().getHeader("Idempotent-Replayed")).isNull();

		Map<String, Object> row = jdbc.queryForMap("select requested_by_kind, requested_by_id, status from refunds");
		assertThat(row.get("requested_by_kind")).isEqualTo("PLATFORM_USER");
		assertThat(((Number) row.get("requested_by_id")).longValue()).isEqualTo(actor.getId());
		drain();
		one(superAdmin(), resource.get("publicId").asString()).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("COMPLETED"));
		assertThat(statusOf(t)).isEqualTo("APPROVED");
	}

	@Test
	void staffMayRefundAnyTenantAndAnUnknownTransactionIs404WithNothingWrittenOrAudited() throws Exception {
		String auth = superAdmin();
		Transaction one = approved(bankPayMerchant(), "10.00");
		Transaction two = approved(bankPayMerchant(), "10.00");

		refund(auth, one.getPublicId(), FULL).andExpect(status().isAccepted());
		refund(auth, two.getPublicId(), FULL).andExpect(status().isAccepted());
		assertThat(refundRows()).isEqualTo(2);
		long audited = auditRows();

		refund(auth, UUID.randomUUID(), FULL).andExpect(status().isNotFound());
		assertThat(refundRows()).isEqualTo(2);
		assertThat(auditRows()).as("404 has no target: no audit row").isEqualTo(audited);
	}

	@Test
	void theMerchantRulesAreReusedNotApprovedWindowPartialAndAmountExceeds() throws Exception {
		String auth = superAdmin();
		Merchant bank = bankPayMerchant();
		Merchant phone = payphoneMerchant();

		Transaction declined = inStatus(bank, "5.00", TransactionStatus.DECLINED);
		refund(auth, declined.getPublicId(), FULL).andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value(Refusal.TRANSACTION_NOT_APPROVED.message()));

		Transaction partial = approved(phone, "25.00");
		refund(auth, partial.getPublicId(), "{\"amount\":10.00,\"reasonCode\":\"DUPLICATE\"}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value(Refusal.PARTIAL_NOT_SUPPORTED.message()));

		Transaction exceeds = approved(bank, "30.00");
		refund(auth, exceeds.getPublicId(), "{\"amount\":10.00,\"reasonCode\":\"OTHER\"}").andExpect(status().isAccepted());
		refund(auth, exceeds.getPublicId(), "{\"amount\":25.00,\"reasonCode\":\"OTHER\"}").andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value(Refusal.AMOUNT_EXCEEDS_REFUNDABLE.message()));

		Transaction late = approved(phone, "12.00");
		clock.set(CUTOFF);
		auth = superAdmin();
		refund(auth, late.getPublicId(), FULL).andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value(Refusal.WINDOW_CLOSED.message()));
		assertThat(refundRows()).isEqualTo(1);
	}

	@Test
	void invalidInputIs422Or400AndWritesNothing() throws Exception {
		String auth = superAdmin();
		Transaction t = approved(bankPayMerchant(), "30.00");

		refund(auth, t.getPublicId(), "{\"amount\":0,\"reasonCode\":\"OTHER\"}").andExpect(status().isUnprocessableEntity());
		refund(auth, t.getPublicId(), "{\"amount\":-1,\"reasonCode\":\"OTHER\"}").andExpect(status().isUnprocessableEntity());
		refund(auth, t.getPublicId(), "{\"amount\":1.234,\"reasonCode\":\"OTHER\"}").andExpect(status().isUnprocessableEntity());
		refund(auth, t.getPublicId(), "{\"amount\":1.00}").andExpect(status().isBadRequest());
		refund(auth, t.getPublicId(), "{\"amount\":1.00,\"reasonCode\":\"BORED\"}").andExpect(status().isBadRequest());
		mvc.perform(postRequest(auth, t.getPublicId(), "{\"reasonCode\":\"OTHER\"}", "bad key!")).andExpect(status().isBadRequest());
		assertThat(refundRows()).isZero();
		assertThat(auditRows()).isZero();
	}

	// ---------------------------------------------------------------------------------------------- idempotency

	@Test
	void theSameKeyFromTheSameStaffUserReplaysAndFromAnotherStaffUserCreatesASecondRefund() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "50.00");
		String first = bearer(staff(SystemRoles.PLATFORM_FINANCE));
		String second = bearer(staff(SystemRoles.PLATFORM_FINANCE));
		String request = "{\"amount\":10.00,\"reasonCode\":\"OTHER\"}";

		MvcResult original = mvc.perform(postRequest(first, t.getPublicId(), request, "key-1")).andExpect(status().isAccepted())
				.andReturn();
		MvcResult replay = mvc.perform(postRequest(first, t.getPublicId(), request, "key-1")).andExpect(status().isAccepted())
				.andReturn();
		assertThat(replay.getResponse().getHeader("Idempotent-Replayed")).isEqualTo("true");
		assertThat(json.readTree(replay.getResponse().getContentAsString()).get("publicId"))
				.isEqualTo(json.readTree(original.getResponse().getContentAsString()).get("publicId"));
		assertThat(refundRows()).isEqualTo(1);
		assertThat(auditRows()).as("one audit row per accepted creation, none for the replay").isEqualTo(1);

		// another staff user may use the same string: it is scoped to the requester
		MvcResult other = mvc.perform(postRequest(second, t.getPublicId(), request, "key-1")).andExpect(status().isAccepted())
				.andReturn();
		assertThat(other.getResponse().getHeader("Idempotent-Replayed")).isNull();
		assertThat(refundRows()).isEqualTo(2);
		assertThat(auditRows()).isEqualTo(2);

		// the same key with another request is 422 and writes nothing
		mvc.perform(postRequest(first, t.getPublicId(), "{\"amount\":11.00,\"reasonCode\":\"OTHER\"}", "key-1"))
				.andExpect(status().isUnprocessableEntity());
		assertThat(refundRows()).isEqualTo(2);
		assertThat(auditRows()).isEqualTo(2);
	}

	// ---------------------------------------------------------------------------------------------- audit

	@Test
	void anAcceptedRefundWritesOneRowAimedAtTheTransactionAndNamingTheRefund() throws Exception {
		Transaction t = approved(bankPayMerchant(), "40.00");
		PlatformUser actor = staff(SystemRoles.PLATFORM_FINANCE);

		JsonNode created = body(mvc.perform(postRequest(bearer(actor), t.getPublicId(), FULL, null)).andExpect(status().isAccepted()));

		List<Map<String, Object>> rows = jdbc.queryForList("select * from admin_audit_log");
		assertThat(rows).hasSize(1);
		Map<String, Object> row = rows.get(0);
		assertThat(row.get("action")).isEqualTo("REFUND_REQUEST");
		assertThat(row.get("target_type")).isEqualTo("TRANSACTION");
		assertThat(row.get("target_public_id")).isEqualTo(t.getPublicId());
		assertThat(row.get("related_public_id")).isEqualTo(UUID.fromString(created.get("publicId").asString()));
		assertThat(row.get("result_code")).isEqualTo("OK");
		assertThat(((Number) row.get("platform_user_id")).longValue()).isEqualTo(actor.getId());
		assertThat(row.toString()).doesNotContain("40.00");

		// and the audit endpoint can filter by the new action
		mvc.perform(get(ADMIN + "/ops/audit?action=REFUND_REQUEST").header("Authorization", superAdmin()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
				.andExpect(jsonPath("$.content[0].action").value("REFUND_REQUEST"))
				.andExpect(jsonPath("$.content[0].targetType").value("TRANSACTION"));
	}

	@Test
	void aRefusedRequestIsAuditedWithAFixedResultAndNoRefundExistsAnd404And422AreNotAudited() throws Exception {
		String auth = superAdmin();
		Transaction declined = inStatus(bankPayMerchant(), "5.00", TransactionStatus.DECLINED);
		Transaction ok = approved(bankPayMerchant(), "5.00");

		refund(auth, declined.getPublicId(), FULL).andExpect(status().isConflict());
		refund(auth, ok.getPublicId(), "{\"amount\":9.00,\"reasonCode\":\"OTHER\"}").andExpect(status().isConflict());

		List<Map<String, Object>> rows = jdbc.queryForList("select * from admin_audit_log order by id");
		assertThat(rows).hasSize(2);
		assertThat(rows).extracting(r -> r.get("result_code")).containsExactly("TRANSACTION_NOT_APPROVED",
				"AMOUNT_EXCEEDS_REFUNDABLE");
		for (Map<String, Object> row : rows) {
			assertThat(row.get("action")).isEqualTo("REFUND_REQUEST");
			assertThat(row.get("target_type")).isEqualTo("TRANSACTION");
			assertThat(row.get("related_public_id")).isNull();
		}
		assertThat(rows.get(0).get("target_public_id")).isEqualTo(declined.getPublicId());
		assertThat(rows.get(1).get("target_public_id")).isEqualTo(ok.getPublicId());
		assertThat(refundRows()).isZero();

		refund(auth, UUID.randomUUID(), FULL).andExpect(status().isNotFound());
		refund(auth, ok.getPublicId(), "{\"amount\":0,\"reasonCode\":\"OTHER\"}").andExpect(status().isUnprocessableEntity());
		refund(auth, ok.getPublicId(), "{\"amount\":1.00}").andExpect(status().isBadRequest());
		assertThat(auditRows()).isEqualTo(2);
	}

	// ---------------------------------------------------------------------------------------------- reads

	/** Three tenants, five refunds at known instants and statuses; returns the refunds in creation order. */
	private List<Refund> seedRefunds(Merchant a, Merchant b, Merchant c) throws Exception {
		PlatformUser actor = staff(SystemRoles.PLATFORM_SUPER_ADMIN);
		List<Refund> refunds = new ArrayList<>();
		String[][] plan = { { "a", "1.00" }, { "a", "2.00" }, { "b", "3.00" }, { "c", "4.00" }, { "b", "5.00" } };
		Map<String, Merchant> by = Map.of("a", a, "b", b, "c", c);
		int day = 0;
		for (String[] step : plan) {
			Transaction t = approved(by.get(step[0]), "50.00");
			clock.set(START.plus(Duration.ofDays(day++)));
			// access tokens expire against the (moving) test clock: mint one per request
			JsonNode created = body(refund(bearer(actor), t.getPublicId(),
					"{\"amount\":" + step[1] + ",\"reasonCode\":\"OTHER\"}").andExpect(status().isAccepted()));
			refunds.add(refundRepository.findByPublicIdAndTenantId(UUID.fromString(created.get("publicId").asString()),
					by.get(step[0]).tenant().getId()).orElseThrow());
		}
		return refunds;
	}

	@Test
	void theListFiltersByTenantStatusAndDatesAndPagesAndSorts() throws Exception {
		Merchant a = bankPayMerchant();
		Merchant b = bankPayMerchant();
		Merchant c = bankPayMerchant();
		List<Refund> refunds = seedRefunds(a, b, c);
		// complete the first and the fourth so the statuses differ
		for (int i : new int[] { 0, 3 }) {
			makeRefundJobDue(refunds.get(i));
		}
		clock.set(START.plus(Duration.ofDays(10)));
		drain();
		String auth = superAdmin();

		JsonNode all = body(list(auth, "").andExpect(status().isOk()));
		assertThat(all.get("totalElements").asInt()).isEqualTo(5);
		assertThat(names(all)).containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages");
		assertThat(names(all.get("content").get(0))).containsExactlyInAnyOrderElementsOf(FIELDS);
		assertThat(all.get("content").get(0).get("publicId").asString()).as("default sort createdAt desc")
				.isEqualTo(refunds.get(4).getPublicId().toString());

		JsonNode tenantB = body(list(auth, "?tenantPublicId=" + b.tenant().getPublicId()).andExpect(status().isOk()));
		assertThat(tenantB.get("totalElements").asInt()).isEqualTo(2);
		for (JsonNode item : tenantB.get("content")) {
			assertThat(item.get("tenantPublicId").asString()).isEqualTo(b.tenant().getPublicId().toString());
		}
		list(auth, "?tenantPublicId=" + UUID.randomUUID()).andExpect(status().isNotFound());

		JsonNode completed = body(list(auth, "?status=COMPLETED").andExpect(status().isOk()));
		assertThat(completed.get("totalElements").asInt()).isEqualTo(refunds.stream().filter(r -> refundStatusOf(r).equals("COMPLETED")).count());
		assertThat(body(list(auth, "?status=REQUESTED")).get("totalElements").asInt()).isEqualTo(
				(int) refunds.stream().filter(r -> refundStatusOf(r).equals("REQUESTED")).count());
		assertThat(body(list(auth, "?status=FAILED")).get("totalElements").asInt()).isEqualTo(
				(int) refunds.stream().filter(r -> refundStatusOf(r).equals("FAILED")).count());

		String from = START.plus(Duration.ofDays(1)).toString();
		String to = START.plus(Duration.ofDays(3)).toString();
		assertThat(body(list(auth, "?createdFrom=" + from + "&createdTo=" + to)).get("totalElements").asInt()).as("inclusive window")
				.isEqualTo(3);
		assertThat(body(list(auth, "?createdFrom=" + from)).get("totalElements").asInt()).isEqualTo(4);
		assertThat(body(list(auth, "?createdTo=" + START)).get("totalElements").asInt()).isEqualTo(1);
		assertThat(body(list(auth, "?tenantPublicId=" + b.tenant().getPublicId() + "&createdFrom=" + to))
				.get("totalElements").asInt()).as("filters combine with AND").isEqualTo(1);

		JsonNode page = body(list(auth, "?size=2&page=1&sort=amount,asc").andExpect(status().isOk()));
		assertThat(page.get("content")).hasSize(2);
		assertThat(page.get("totalPages").asInt()).isEqualTo(3);
		assertThat(page.get("content").get(0).get("amount").asDouble()).isEqualTo(3.0);
		assertThat(page.get("content").get(1).get("amount").asDouble()).isEqualTo(4.0);
	}

	@Test
	void invalidListInputIs400() throws Exception {
		String auth = superAdmin();
		for (String query : List.of("?status=NOPE", "?page=-1", "?size=0", "?size=101", "?sort=id", "?sort=tenantId,asc",
				"?sort=createdAt,sideways", "?sort=createdAt;drop table refunds", "?createdFrom=yesterday",
				"?tenantPublicId=not-a-uuid")) {
			list(auth, query).andExpect(status().isBadRequest());
		}
	}

	@Test
	void oneRefundOfAnyTenantIsReadByPublicIdAndAnUnknownOneIs404() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "8.00");
		JsonNode created = body(refund(superAdmin(), t.getPublicId(), FULL).andExpect(status().isAccepted()));

		one(bearer(staff(SystemRoles.PLATFORM_SUPPORT)), created.get("publicId").asString()).andExpect(status().isOk())
				.andExpect(jsonPath("$.transactionId").value(t.getPublicId().toString()))
				.andExpect(jsonPath("$.tenantSlug").value(m.tenant().getSlug()))
				.andExpect(jsonPath("$.requestedByKind").value("PLATFORM_USER"));
		one(superAdmin(), UUID.randomUUID()).andExpect(status().isNotFound());
		one(superAdmin(), "not-a-uuid").andExpect(status().isBadRequest());
	}

	@Test
	void aRefundRequestedWithAnApiKeyShowsInTheStaffViewsAsApiKey() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "8.00");
		Refund r = refunds.create(request(m, t, null)).refund();

		one(superAdmin(), r.getPublicId()).andExpect(status().isOk()).andExpect(jsonPath("$.requestedByKind").value("API_KEY"));
	}

	// ---------------------------------------------------------------------------------------------- shape and statements

	@Test
	void noResponseShowsAnInternalIdATokenOrIdempotencyData() throws Exception {
		Merchant m = bankPayMerchant();
		Transaction t = approved(m, "30.00");
		PlatformUser actor = staff(SystemRoles.PLATFORM_SUPER_ADMIN);
		String auth = bearer(actor);
		String key = "secret-idempotency-key-123";

		String created = mvc.perform(postRequest(auth, t.getPublicId(), "{\"amount\":5.00,\"reasonCode\":\"FRAUD\"}", key))
				.andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
		Refund stored = refundRepository.findAll().get(0);
		String publicId = json.readTree(created).get("publicId").asString();
		String listed = list(auth, "").andReturn().getResponse().getContentAsString();
		String single = one(auth, publicId).andReturn().getResponse().getContentAsString();
		String replay = mvc.perform(postRequest(auth, t.getPublicId(), "{\"amount\":5.00,\"reasonCode\":\"FRAUD\"}", key))
				.andReturn().getResponse().getContentAsString();

		for (String text : List.of(created, listed, single, replay)) {
			assertThat(text).doesNotContain(BANK_TOKEN).doesNotContain(key).doesNotContain(stored.getRequestHash())
					.doesNotContain(m.apiKey()).doesNotContain("requestedById").doesNotContain("idempotency")
					.doesNotContain("\"id\"").doesNotContain("tenantId").doesNotContain("\"transactionId\":" + t.getId())
					.doesNotContain("TOKEN").doesNotContain("token");
			JsonNode node = json.readTree(text);
			List<JsonNode> items = new ArrayList<>();
			if (node.has("content")) {
				node.get("content").forEach(items::add);
			}
			else {
				items.add(node);
			}
			for (JsonNode item : items) {
				for (String field : names(item)) {
					assertThat(FIELDS).as(field).contains(field);
				}
				for (JsonNode value : item) {
					if (value.isNumber() && !"amount".equals(value.asString())) {
						assertThat(value.asDouble()).as("only the amount is numeric").isEqualTo(5.0);
					}
				}
			}
		}
	}

	private Statistics statistics() {
		Statistics s = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
		s.setStatisticsEnabled(true);
		return s;
	}

	private long statements(String auth, String query) throws Exception {
		Statistics stats = statistics();
		detachAll();
		stats.clear();
		list(auth, query).andExpect(status().isOk());
		return stats.getPrepareStatementCount();
	}

	@Test
	void theListRunsAConstantNumberOfStatementsWhateverTheNumberOfRefundsAndTenants() throws Exception {
		Merchant a = bankPayMerchant();
		Merchant b = bankPayMerchant();
		Merchant c = bankPayMerchant();
		seedRefunds(a, b, c);
		String auth = superAdmin();
		String tenant = "?tenantPublicId=" + a.tenant().getPublicId();
		String everything = "?status=REQUESTED&createdFrom=" + START + "&createdTo=" + START.plus(Duration.ofDays(30))
				+ "&tenantPublicId=" + a.tenant().getPublicId() + "&sort=amount,asc&size=100";
		long plain = statements(auth, "");
		long byTenant = statements(auth, tenant);
		long byAll = statements(auth, everything);
		long singleOne = singleStatements(auth, refundRepository.findAll().get(0).getPublicId());

		for (int i = 0; i < 6; i++) {
			Merchant extra = bankPayMerchant();
			Transaction t = approved(extra, "20.00");
			refund(auth, t.getPublicId(), "{\"amount\":1.00,\"reasonCode\":\"OTHER\"}").andExpect(status().isAccepted());
		}

		assertThat(statements(auth, "")).as("list").isEqualTo(plain);
		assertThat(statements(auth, tenant)).as("tenant filter").isEqualTo(byTenant);
		assertThat(statements(auth, everything)).as("every filter").isEqualTo(byAll);
		assertThat(singleStatements(auth, refundRepository.findAll().get(0).getPublicId())).as("one").isEqualTo(singleOne);
		assertThat(refundRows()).isEqualTo(11);
		// absolute: the list adds only its data and its count to what every authenticated admin request costs
		assertThat(byTenant).as("a tenant filter adds exactly one lookup").isEqualTo(plain + 1);
		assertThat(byAll).isEqualTo(byTenant);
	}

	private long singleStatements(String auth, UUID publicId) throws Exception {
		Statistics stats = statistics();
		detachAll();
		stats.clear();
		one(auth, publicId).andExpect(status().isOk());
		return stats.getPrepareStatementCount();
	}
}
