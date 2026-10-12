package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.ops.AdminRefundService;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.service.RoleAssignmentService;
import com.kodicia.billing.transactions.domain.RefundReason;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The staff refund and its audit row with REAL commits and rollbacks (T35b): they commit together, a refusal commits only its
 * audit row, and when the surrounding transaction fails AFTER the refund was recorded neither the refund, its job, its history
 * event nor the audit row survives. Not transactional itself; it removes everything it created. H2 here, PostgreSQL in the Pg
 * subclass.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class AdminRefundCommittedTest extends RefundTestSupport {

	@Autowired
	PlatformTransactionManager transactionManager;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	AccessTokenService accessTokens;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	RoleAssignmentService assignments;
	@Autowired
	AdminRefundService staffRefunds;

	private final List<Merchant> merchants = new ArrayList<>();
	private final List<PlatformUser> users = new ArrayList<>();

	@AfterEach
	void cleanUp() {
		jdbc.update("delete from admin_audit_log");
		jdbc.update("delete from outbox_jobs");
		for (Merchant m : merchants) {
			Long tenantId = m.tenant().getId();
			List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?", Long.class,
					tenantId);
			jdbc.update("delete from refunds where tenant_id = ?", tenantId);
			jdbc.update("delete from transactions where tenant_id = ?", tenantId);
			jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
			jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
			jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
			jdbc.update("delete from tenants where id = ?", tenantId);
			gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
		}
		for (PlatformUser user : users) {
			jdbc.update("delete from platform_user_roles where platform_user_id = ?", user.getId());
			jdbc.update("delete from platform_users where id = ?", user.getId());
		}
	}

	private Merchant bankPay() {
		Merchant m = bankPayMerchant();
		merchants.add(m);
		return m;
	}

	private PlatformUser finance() {
		PlatformUser user = platformUsers.saveAndFlush(
				PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com", "HASH", "Sta", "Ff"));
		assignments.assignPlatformRole(user.getId(), SystemRoles.PLATFORM_FINANCE);
		users.add(user);
		return user;
	}

	private String bearer(PlatformUser user) {
		return "Bearer " + new AdminTokens(platformUsers, accessTokens, encoder, assignments).plainTokenFor(user);
	}

	private long count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Long.class);
	}

	private void staffPost(String auth, UUID transaction, String body, int expected) throws Exception {
		mvc.perform(post("/api/v1/admin/transactions/" + transaction + "/refunds").header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().is(expected));
	}

	private static final class Boom extends RuntimeException {
	}

	@Test
	void anAcceptedRefundAndItsAuditRowAreCommittedTogether() throws Exception {
		Transaction t = approved(bankPay(), "20.00");
		PlatformUser actor = finance();

		staffPost(bearer(actor), t.getPublicId(), "{\"reasonCode\":\"CUSTOMER_REQUEST\"}", 202);

		assertThat(count("refunds")).isEqualTo(1);
		assertThat(count("admin_audit_log")).isEqualTo(1);
		Map<String, Object> row = jdbc.queryForMap("select action, result_code, platform_user_id, target_public_id, related_public_id "
				+ "from admin_audit_log");
		assertThat(row.get("action")).isEqualTo("REFUND_REQUEST");
		assertThat(row.get("result_code")).isEqualTo("OK");
		assertThat(((Number) row.get("platform_user_id")).longValue()).isEqualTo(actor.getId());
		assertThat(row.get("target_public_id")).isEqualTo(t.getPublicId());
		assertThat(row.get("related_public_id")).isEqualTo(jdbc.queryForObject("select public_id from refunds", UUID.class));
	}

	@Test
	void aRefusedRequestCommitsOnlyItsAuditRow() throws Exception {
		Transaction declined = inStatus(bankPay(), "5.00", TransactionStatus.DECLINED);

		staffPost(bearer(finance()), declined.getPublicId(), "{\"reasonCode\":\"CUSTOMER_REQUEST\"}", 409);

		assertThat(count("refunds")).isZero();
		assertThat(count("outbox_jobs")).isZero();
		assertThat(jdbc.queryForObject("select result_code from admin_audit_log", String.class)).isEqualTo("TRANSACTION_NOT_APPROVED");
	}

	@Test
	void whenTheSurroundingTransactionFailsAfterTheRefundNeitherItNorItsRowSurvives() {
		Transaction t = approved(bankPay(), "20.00");
		PlatformUser actor = finance();
		TransactionTemplate tx = new TransactionTemplate(transactionManager);

		assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
			staffRefunds.create(actor.getPublicId(), t.getPublicId(), new BigDecimal("5.00"), RefundReason.OTHER, "key-rollback");
			assertThat(count("refunds")).as("visible inside the transaction").isEqualTo(1);
			assertThat(count("admin_audit_log")).isEqualTo(1);
			throw new Boom();
		})).isInstanceOf(Boom.class);

		assertThat(count("refunds")).isZero();
		assertThat(count("admin_audit_log")).isZero();
		assertThat(count("outbox_jobs")).isZero();
		assertThat(jdbc.queryForObject("select count(*) from transaction_events where transaction_id = ? and event_type like 'REFUND_%'",
				Long.class, t.getId())).isZero();

		// the same key is free again, and committing the same work keeps both
		tx.executeWithoutResult(s -> staffRefunds.create(actor.getPublicId(), t.getPublicId(), new BigDecimal("5.00"),
				RefundReason.OTHER, "key-rollback"));
		assertThat(count("refunds")).isEqualTo(1);
		assertThat(count("admin_audit_log")).isEqualTo(1);
	}
}
