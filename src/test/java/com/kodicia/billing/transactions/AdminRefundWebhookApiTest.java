package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.service.RoleAssignmentService;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeHostResolver;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeWebhookSender;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.webhook.WebhookSendResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The staff views and the audited redelivery of a refund's webhook ({@code /api/v1/admin/refunds/{id}/webhooks}): the attempts of
 * the refund delivery log, the same rules as the transaction redelivery (a finished job, five per 24 hours, 409 while in flight),
 * one audit row per request with target type REFUND, and the permissions (ops:read / ops:write, deny by default).
 */
public class AdminRefundWebhookApiTest extends RefundWebhookCommittedSupport {

	static final String BASE = "/api/v1/admin/refunds/";
	static final String DENIED = "The required permission is missing.";
	static final String NOT_REDELIVERABLE = "This refund has no webhook delivery that can be sent again.";
	static final String IN_FLIGHT = "The webhook is still being delivered. Wait until it succeeds or fails, then ask again.";
	static final String LIMIT = "At most 5 redeliveries per refund are allowed every 24 hours.";
	static final List<String> ATTEMPT_FIELDS = List.of("eventId", "attemptNo", "eventType", "outcome", "httpStatus", "durationMs",
			"occurredAt");

	@Autowired
	FakeHostResolver resolver;
	@Autowired
	FakeWebhookSender sender;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	AccessTokenService accessTokens;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	RoleAssignmentService assignments;

	private final ObjectMapper json = new ObjectMapper();

	@BeforeEach
	void resetFakes() {
		resolver.reset();
		sender.reset();
	}

	// ---------------------------------------------------------------------------------------------- helpers

	private PlatformUser staff(UUID... systemRoles) {
		PlatformUser user = platformUsers
				.saveAndFlush(PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com", "HASH", "Sta", "Ff"));
		users.add(user);
		for (UUID role : systemRoles) {
			assignments.assignPlatformRole(user.getId(), role);
		}
		return user;
	}

	private String bearer(PlatformUser user) {
		return "Bearer " + new AdminTokens(platformUsers, accessTokens, encoder, assignments).plainTokenFor(user);
	}

	private String superAdmin() {
		return bearer(staff(SystemRoles.PLATFORM_SUPER_ADMIN));
	}

	private ResultActions attempts(String auth, Object refund) throws Exception {
		return mvc.perform(get(BASE + refund + "/webhooks").header("Authorization", auth));
	}

	private ResultActions redeliver(String auth, Object refund) throws Exception {
		return mvc.perform(post(BASE + refund + "/webhooks/redeliver").header("Authorization", auth));
	}

	private JsonNode body(ResultActions actions) throws Exception {
		return json.readTree(actions.andReturn().getResponse().getContentAsString());
	}

	private void assertProblem(ResultActions r, int status, String detail) throws Exception {
		r.andExpect(status().is(status)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.status").value(status)).andExpect(jsonPath("$.detail").value(detail));
	}

	/** A COMPLETED refund whose webhook was delivered once (job DONE, one logged attempt). */
	private Refund delivered() {
		Refund refund = refundOf(configured());
		drain();
		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("DONE");
		return refund;
	}

	private List<Map<String, Object>> audit() {
		return jdbc.queryForList("select action, target_type, target_public_id, result_code from admin_audit_log order by id");
	}

	private static List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	// ---------------------------------------------------------------------------------------------- the view

	@Test
	void theAttemptsComeOldestFirstWithAClosedFieldList() throws Exception {
		Refund refund = delivered();
		jdbc.update("update outbox_jobs set status = 'PENDING', next_attempt_at = ? where type = ? and aggregate_id = ?",
				java.sql.Timestamp.from(clock.instant().minusSeconds(1)), TYPE, refund.getId());
		sender.behaviour = r -> WebhookSendResult.response(503);
		drain();

		JsonNode node = body(attempts(superAdmin(), refund.getPublicId()).andExpect(status().isOk()));

		assertThat(node.get("refundId").asString()).isEqualTo(refund.getPublicId().toString());
		assertThat(node.get("attempts")).hasSize(2);
		assertThat(names(node.get("attempts").get(0))).containsExactlyElementsOf(ATTEMPT_FIELDS);
		assertThat(node.get("attempts").get(0).get("attemptNo").asInt()).isEqualTo(1);
		assertThat(node.get("attempts").get(0).get("outcome").asString()).isEqualTo("OK");
		assertThat(node.get("attempts").get(0).get("eventType").asString()).isEqualTo("refund.completed");
		assertThat(node.get("attempts").get(1).get("outcome").asString()).isEqualTo("HTTP_ERROR");
		assertThat(node.get("attempts").get(1).get("httpStatus").asInt()).isEqualTo(503);
		assertThat(node.toString()).doesNotContain(SECRET).doesNotContain("hooks.example.com").doesNotContain("very-private-token");
		assertThat(audit()).as("a read is not audited").isEmpty();
	}

	@Test
	void aRefundThatWasNeverAttemptedHasAnEmptyList() throws Exception {
		Refund refund = refundOf(unconfigured());

		attempts(superAdmin(), refund.getPublicId()).andExpect(status().isOk()).andExpect(jsonPath("$.attempts").isEmpty());
	}

	@Test
	void anUnknownRefundIs404ForBothCallsAndNothingIsAudited() throws Exception {
		String auth = superAdmin();
		attempts(auth, UUID.randomUUID()).andExpect(status().isNotFound());
		redeliver(auth, UUID.randomUUID()).andExpect(status().isNotFound());
		assertThat(audit()).isEmpty();
	}

	// ---------------------------------------------------------------------------------------------- redelivery

	@Test
	void anAcceptedRedeliveryResetsTheJobAuditsOkAndTheNextAttemptContinuesTheCountWithTheHint() throws Exception {
		Refund refund = delivered();
		String eventId = (String) jdbc.queryForObject("select cast(event_id as varchar) from refund_webhook_deliveries "
				+ "where refund_id = ?", String.class, refund.getId());

		JsonNode accepted = body(redeliver(superAdmin(), refund.getPublicId()).andExpect(status().isAccepted()));

		assertThat(names(accepted)).containsExactly("refundId", "eventId", "status");
		assertThat(accepted.get("refundId").asString()).isEqualTo(refund.getPublicId().toString());
		assertThat(accepted.get("eventId").asString()).isEqualTo(eventId);
		assertThat(accepted.get("status").asString()).isEqualTo("QUEUED");
		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("PENDING");
		assertThat(audit()).hasSize(1);
		assertThat(audit().get(0)).containsEntry("action", "WEBHOOK_REDELIVER").containsEntry("target_type", "REFUND")
				.containsEntry("result_code", "OK");
		assertThat(audit().get(0).get("target_public_id").toString()).isEqualTo(refund.getPublicId().toString());

		drain();

		assertThat(sender.requests).hasSize(2);
		assertThat(sender.requests.get(1).headers()).containsEntry("Kodicia-Redelivery", "true")
				.containsEntry("Kodicia-Event-Id", eventId);
		JsonNode node = body(attempts(superAdmin(), refund.getPublicId()));
		assertThat(node.get("attempts")).hasSize(2);
		assertThat(node.get("attempts").get(1).get("attemptNo").asInt()).isEqualTo(2);
	}

	@Test
	void aWebhookStillInFlightIs409AndAuditedAsRefused() throws Exception {
		Refund refund = delivered();
		String auth = superAdmin();
		redeliver(auth, refund.getPublicId()).andExpect(status().isAccepted());

		assertProblem(redeliver(auth, refund.getPublicId()), 409, IN_FLIGHT);

		assertThat(audit()).extracting(r -> r.get("result_code")).containsExactly("OK", "JOB_IN_FLIGHT");
	}

	@Test
	void aRefundThatIsNotFinalIs409AndAuditedAsRefundNotFinal() throws Exception {
		Refund notFinal = refundOf(unconfigured());

		assertProblem(redeliver(superAdmin(), notFinal.getPublicId()), 409, NOT_REDELIVERABLE);

		assertThat(audit()).extracting(r -> r.get("result_code")).containsExactly("REFUND_NOT_FINAL");
		assertThat(audit().get(0)).containsEntry("target_type", "REFUND");
	}

	@Test
	void aFinalRefundWithoutAWebhookJobIs409AndAuditedAsNoWebhookJob() throws Exception {
		Refund refund = refundOf(unconfigured());
		drain();
		jdbc.update("delete from outbox_jobs where type = ? and aggregate_id = ?", TYPE, refund.getId());

		assertProblem(redeliver(superAdmin(), refund.getPublicId()), 409, NOT_REDELIVERABLE);

		assertThat(audit()).extracting(r -> r.get("result_code")).containsExactly("NO_WEBHOOK_JOB");
	}

	@Test
	void aSkippedWebhookCannotBeRedelivered() throws Exception {
		Refund refund = refundOf(unconfigured());
		drain();
		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("SKIPPED");

		assertProblem(redeliver(superAdmin(), refund.getPublicId()), 409, NOT_REDELIVERABLE);

		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("SKIPPED");
		assertThat(audit()).extracting(r -> r.get("result_code")).containsExactly("JOB_SKIPPED");
	}

	@Test
	void theSixthRedeliveryInADayIsRefusedWith409AndAuditedAsRateLimited() throws Exception {
		Refund refund = delivered();
		String auth = superAdmin();
		for (int i = 0; i < 5; i++) {
			redeliver(auth, refund.getPublicId()).andExpect(status().isAccepted());
			drain();
		}
		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("DONE");

		assertProblem(redeliver(auth, refund.getPublicId()), 409, LIMIT);

		assertThat(audit()).extracting(r -> r.get("result_code")).containsExactly("OK", "OK", "OK", "OK", "OK", "RATE_LIMITED");
		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("DONE");

		clock.set(clock.instant().plus(java.time.Duration.ofHours(25)));
		redeliver(superAdmin(), refund.getPublicId()).andExpect(status().isAccepted());
	}

	@Test
	void aDeadWebhookCanBeRedelivered() throws Exception {
		Refund refund = delivered();
		jdbc.update("update outbox_jobs set status = 'DEAD', attempts = 8, last_error = 'HTTP_503' where type = ? and aggregate_id = ?",
				TYPE, refund.getId());
		redeliver(superAdmin(), refund.getPublicId()).andExpect(status().isAccepted());

		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("PENDING");
	}

	// ---------------------------------------------------------------------------------------------- permissions

	@Test
	void aUserWithoutRolesIs403NamingThePermissionAndNothingChanges() throws Exception {
		Refund refund = delivered();
		String auth = bearer(staff());

		attempts(auth, refund.getPublicId()).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value(DENIED)).andExpect(jsonPath("$.requiredPermission").value("ops:read"));
		redeliver(auth, refund.getPublicId()).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("ops:write"));

		assertThat(jobStatus(TYPE, refund.getId())).isEqualTo("DONE");
		assertThat(audit()).isEmpty();
	}

	@Test
	void readOnlyStaffMayListButNotRedeliverAndSupportMayDoBoth() throws Exception {
		Refund refund = delivered();
		String reader = bearer(staff(SystemRoles.PLATFORM_READ_ONLY));
		String support = bearer(staff(SystemRoles.PLATFORM_SUPPORT));

		attempts(reader, refund.getPublicId()).andExpect(status().isOk());
		redeliver(reader, refund.getPublicId()).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("ops:write"));
		attempts(support, refund.getPublicId()).andExpect(status().isOk());
		redeliver(support, refund.getPublicId()).andExpect(status().isAccepted());
	}

	@Test
	void aTenantTokenAndNoTokenAreRefused() throws Exception {
		Refund refund = delivered();
		String tenant = "Bearer " + new AdminTokens(platformUsers, accessTokens, encoder, assignments).tenantToken();

		attempts(tenant, refund.getPublicId()).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").doesNotExist());
		mvc.perform(get(BASE + refund.getPublicId() + "/webhooks")).andExpect(status().isUnauthorized());
		mvc.perform(post(BASE + refund.getPublicId() + "/webhooks/redeliver")).andExpect(status().isUnauthorized());
	}
}
