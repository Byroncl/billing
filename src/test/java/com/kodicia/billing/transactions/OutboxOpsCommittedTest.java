package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.ops.AuditResult;
import com.kodicia.billing.ops.OpsActionResult;
import com.kodicia.billing.ops.OpsConflictException;
import com.kodicia.billing.ops.OutboxOpsService;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The staff audit trail with REAL commits: the audit row and the effect of an action commit or roll back together, in one
 * database transaction, whatever fails.
 */
@Import(AdminTokens.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class OutboxOpsCommittedTest extends TransactionsTestSupport {

	@Autowired
	AdminTokens admin;
	@Autowired
	OutboxOpsService ops;
	@Autowired
	OutboxService outbox;
	@Autowired
	OutboxJobRepository jobs;
	@Autowired
	PlatformTransactionManager transactionManager;

	private Merchant merchant;
	private Transaction finalTransaction;
	private OutboxJob deadWebhook;

	@BeforeEach
	void setUp() {
		merchant = merchantWithAdapter();
		finalTransaction = seedTransaction(merchant, "committed-1", "5.00", TransactionStatus.APPROVED, Instant.now());
		deadWebhook = deadJob("WEBHOOK", finalTransaction);
	}

	@AfterEach
	void cleanUp() {
		Long tenantId = merchant.tenant().getId();
		List<Long> gatewayIds = jdbc.queryForList("select gateway_id from tenant_gateways where tenant_id = ?", Long.class,
				tenantId);
		jdbc.update("delete from admin_audit_log");
		jdbc.update("delete from outbox_jobs");
		jdbc.update("delete from transactions where tenant_id = ?", tenantId);
		jdbc.update("delete from checkout_sessions where tenant_id = ?", tenantId);
		jdbc.update("delete from tenant_gateways where tenant_id = ?", tenantId);
		jdbc.update("delete from api_keys where tenant_id = ?", tenantId);
		jdbc.update("delete from tenants where id = ?", tenantId);
		gatewayIds.forEach(id -> jdbc.update("delete from gateways where id = ?", id));
	}

	private OutboxJob deadJob(String type, Transaction t) {
		OutboxJob job = outbox.enqueue(type, t.getId(), Map.of("note", "x"));
		jdbc.update("update outbox_jobs set status = 'DEAD', attempts = 8, last_error = 'HTTP_503' where id = ?", job.getId());
		return jobs.findById(job.getId()).orElseThrow();
	}

	private long auditRows() {
		return jdbc.queryForObject("select count(*) from admin_audit_log", Long.class);
	}

	private String jobStatus(OutboxJob job) {
		return jdbc.queryForObject("select status from outbox_jobs where id = ?", String.class, job.getId());
	}

	private UUID actor() {
		return admin.seeded().getPublicId();
	}

	@Test
	void rollingBackAfterARetryLeavesNeitherTheEffectNorTheAuditRow() {
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
			OpsActionResult result = ops.retry(deadWebhook.getPublicId(), actor());
			assertThat(result.result()).isEqualTo(AuditResult.OK);
			assertThat(jobStatus(deadWebhook)).as("the effect is visible inside the open transaction").isEqualTo("PENDING");
			assertThat(auditRows()).as("and so is its audit row (same transaction)").isEqualTo(1);
			throw new IllegalStateException("simulated failure before commit");
		})).isInstanceOf(IllegalStateException.class);

		assertThat(jobStatus(deadWebhook)).isEqualTo("DEAD");
		assertThat(auditRows()).isZero();
	}

	@Test
	void rollingBackAfterACancelLeavesNeitherTheEffectNorTheAuditRow() {
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
			assertThat(ops.cancel(deadWebhook.getPublicId(), actor()).result()).isEqualTo(AuditResult.OK);
			assertThat(jobStatus(deadWebhook)).isEqualTo("SKIPPED");
			assertThat(auditRows()).isEqualTo(1);
			throw new IllegalStateException("simulated failure before commit");
		})).isInstanceOf(IllegalStateException.class);

		assertThat(jobStatus(deadWebhook)).isEqualTo("DEAD");
		assertThat(auditRows()).isZero();
	}

	@Test
	void ifTheAuditRowCannotBeWrittenTheEffectIsRolledBackToo() {
		jdbc.execute("alter table admin_audit_log add constraint ck_test_block_audit check (1 = 0)");
		try {
			assertThatThrownBy(() -> ops.retry(deadWebhook.getPublicId(), actor())).isInstanceOf(RuntimeException.class);
		}
		finally {
			jdbc.execute("alter table admin_audit_log drop constraint ck_test_block_audit");
		}
		assertThat(jobStatus(deadWebhook)).as("no audit row, so no effect").isEqualTo("DEAD");
		assertThat(auditRows()).isZero();
	}

	@Test
	void theActionAndItsAuditRowCommitTogetherThroughTheApi() throws Exception {
		mvc.perform(post("/api/v1/admin/ops/outbox/jobs/" + deadWebhook.getPublicId() + "/retry").header("Authorization",
				admin.bearer())).andExpect(status().isOk());

		assertThat(jobStatus(deadWebhook)).isEqualTo("PENDING");
		assertThat(jdbc.queryForList("select action, result_code from admin_audit_log")).hasSize(1).first().satisfies(
				row -> assertThat(row).containsEntry("action", "OUTBOX_RETRY").containsEntry("result_code", "OK"));
	}

	@Test
	void aRefusedActionIsRecordedAndStaysCommitted() throws Exception {
		OutboxJob charge = deadJob("CHARGE", finalTransaction);

		mvc.perform(post("/api/v1/admin/ops/outbox/jobs/" + charge.getPublicId() + "/retry").header("Authorization",
				admin.bearer())).andExpect(status().isConflict());

		assertThat(jobStatus(charge)).isEqualTo("DEAD");
		assertThat(jdbc.queryForList("select action, result_code from admin_audit_log")).hasSize(1).first().satisfies(
				row -> assertThat(row).containsEntry("action", "OUTBOX_RETRY").containsEntry("result_code",
						"TRANSACTION_FINAL"));
	}

	@Test
	void aJobClaimedByAWorkerMeanwhileIsAConflictWithNoEffectAndNoAuditRow() {
		OutboxJob pending = outbox.enqueue("WEBHOOK", seedTransaction(merchant, "committed-2", "6.00",
				TransactionStatus.FAILED, Instant.now()).getId(), Map.of("note", "x"));
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		TransactionTemplate other = new TransactionTemplate(transactionManager);
		other.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);

		assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
			// The action's own transaction has already read the job when a worker claims it in another transaction.
			jobs.findByPublicId(pending.getPublicId()).orElseThrow();
			other.executeWithoutResult(t -> jdbc.update(
					"update outbox_jobs set status = 'PROCESSING', version = version + 1 where id = ?", pending.getId()));
			ops.retry(pending.getPublicId(), actor());
		})).isInstanceOf(OpsConflictException.class)
				.hasMessage("The job changed while the request was processed. Reload and try again.");

		assertThat(jobStatus(pending)).isEqualTo("PROCESSING");
		assertThat(auditRows()).isZero();
	}
}
