package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.ops.AuditResult;
import com.kodicia.billing.ops.OutboxOpsQueries;
import com.kodicia.billing.ops.OutboxOpsService;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * The outbox views for the jobs whose aggregate is a REFUND, not a transaction (T35a): the REFUND and REFUND_WEBHOOK jobs reach
 * their transaction and tenant THROUGH the refund, never by treating the refund id as a transaction id (which showed another
 * tenant's transaction whenever the two ids happened to match). Jobs of other aggregates (REENCRYPT) show no transaction or tenant.
 */
public class RefundOutboxOpsTest extends RefundTestSupport {

	@Autowired
	OutboxOpsService ops;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	PasswordEncoder encoder;

	private Page<OutboxOpsQueries.JobRow> jobs(String type) {
		return ops.list(new OutboxOpsQueries.Filter(type, null, null, null), PageRequest.of(0, 100));
	}

	@Test
	void aRefundJobShowsItsOwnTransactionAndTenant() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Refund refund = refunds.create(request(m, t, null)).refund();

		OutboxOpsQueries.JobRow row = jobs("REFUND").getContent().stream()
				.filter(r -> r.transactionPublicId() != null && r.transactionPublicId().equals(t.getPublicId())).findFirst()
				.orElseThrow();

		assertThat(row.type()).isEqualTo("REFUND");
		assertThat(row.tenantPublicId()).isEqualTo(m.tenant().getPublicId());
		assertThat(row.tenantName()).isEqualTo(m.tenant().getName());
		assertThat(refund.getStatus().name()).isEqualTo("REQUESTED");
	}

	@Test
	void aRefundIdThatEqualsAnotherTenantsTransactionIdStillShowsTheRightOwner() {
		Merchant mine = payphoneMerchant();
		Merchant other = payphoneMerchant();
		Transaction mineTx = approved(mine, "25.00");
		Transaction otherTx = approved(other, "11.00");
		// A refund of MY transaction whose own id is the id of the OTHER tenant's transaction: the old join on the aggregate id
		// would have shown the other tenant's transaction and name.
		Instant now = Instant.parse("2026-03-10T15:00:00Z");
		jdbc.update("insert into refunds (id, public_id, tenant_id, transaction_id, amount, status, reason_code, requested_by_kind, "
				+ "requested_by_id, created_at, updated_at, version) values (?, ?, ?, ?, 5.00, 'REQUESTED', 'OTHER', 'API_KEY', ?, ?, ?, 0)",
				otherTx.getId(), UUID.randomUUID(), mine.tenant().getId(), mineTx.getId(), mine.key().getId(),
				Timestamp.from(now), Timestamp.from(now));
		jdbc.update("insert into outbox_jobs (public_id, type, aggregate_id, status, attempts, max_attempts, next_attempt_at, "
				+ "created_at, updated_at, version) values (?, 'REFUND', ?, 'PENDING', 0, 5, ?, ?, ?, 0)", UUID.randomUUID(),
				otherTx.getId(), Timestamp.from(now), Timestamp.from(now), Timestamp.from(now));

		OutboxOpsQueries.JobRow row = jobs("REFUND").getContent().stream()
				.filter(r -> r.transactionPublicId() != null && r.transactionPublicId().equals(mineTx.getPublicId())).findFirst()
				.orElseThrow();
		assertThat(row.tenantPublicId()).isEqualTo(mine.tenant().getPublicId());
		assertThat(jobs("REFUND").getContent()).noneMatch(r -> otherTx.getPublicId().equals(r.transactionPublicId()));
	}

	@Test
	void aJobWhoseAggregateIsNotATransactionShowsNoTransactionOrTenant() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		Instant now = Instant.parse("2026-03-10T15:00:00Z");
		// REENCRYPT-like job: the aggregate id happens to be a transaction id but means something else.
		jdbc.update("insert into outbox_jobs (public_id, type, aggregate_id, status, attempts, max_attempts, next_attempt_at, "
				+ "created_at, updated_at, version) values (?, 'REENCRYPT', ?, 'PENDING', 0, 5, ?, ?, ?, 0)", UUID.randomUUID(),
				t.getId(), Timestamp.from(now), Timestamp.from(now), Timestamp.from(now));

		OutboxOpsQueries.JobRow row = jobs("REENCRYPT").getContent().stream().findFirst().orElseThrow();

		assertThat(row.transactionPublicId()).isNull();
		assertThat(row.tenantPublicId()).isNull();
	}

	@Test
	void theWebhookOfARefundIsListedThroughTheRefundAndTheTransactionJobsKeepTheirJoin() {
		Merchant m = payphoneMerchant();
		webhookSettings(m, "https://hooks.example.com/in", "whsec_ops_test_secret");
		Transaction t = approved(m, "25.00");
		refunds.create(request(m, t, null));
		drain();

		OutboxOpsQueries.JobRow webhook = jobs("REFUND_WEBHOOK").getContent().stream()
				.filter(r -> t.getPublicId().equals(r.transactionPublicId())).findFirst().orElseThrow();
		assertThat(webhook.tenantPublicId()).isEqualTo(m.tenant().getPublicId());

		Transaction other = seedTransaction(m, "order-w", "3.00", TransactionStatus.APPROVED, Instant.now());
		jdbc.update("insert into outbox_jobs (public_id, type, aggregate_id, status, attempts, max_attempts, next_attempt_at, "
				+ "created_at, updated_at, version) values (?, 'WEBHOOK', ?, 'PENDING', 0, 5, ?, ?, ?, 0)", UUID.randomUUID(),
				other.getId(), Timestamp.from(Instant.now()), Timestamp.from(Instant.now()), Timestamp.from(Instant.now()));
		assertThat(jobs("WEBHOOK").getContent()).anyMatch(r -> other.getPublicId().equals(r.transactionPublicId())
				&& m.tenant().getPublicId().equals(r.tenantPublicId()));
	}

	@Test
	void theTransactionFilterFindsTheRefundJobsOfThatTransaction() {
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		refunds.create(request(m, t, null));

		Page<OutboxOpsQueries.JobRow> page = ops.list(new OutboxOpsQueries.Filter(null, null, null, t.getPublicId()),
				PageRequest.of(0, 20));

		assertThat(page.getContent()).extracting(OutboxOpsQueries.JobRow::type).containsExactly("REFUND");
	}

	@Test
	void theSummaryListsBothRefundTypesEvenWhenEmptyAndCountsThem() {
		OutboxOpsService.Summary empty = ops.summary();
		assertThat(OutboxOpsService.KNOWN_TYPES).contains("REFUND", "REFUND_WEBHOOK");
		assertThat(empty.types()).extracting(OutboxOpsService.TypeSummary::type).contains("REFUND", "REFUND_WEBHOOK");

		Merchant m = payphoneMerchant();
		refunds.create(request(m, approved(m, "25.00"), null));

		long pending = ops.summary().types().stream().filter(s -> s.type().equals("REFUND")).findFirst().orElseThrow()
				.counts().get(com.kodicia.billing.outbox.OutboxStatus.PENDING);
		assertThat(pending).isGreaterThanOrEqualTo(1);
	}

	@Test
	void retryAndCancelOfARefundJobFollowTheGenericRules() {
		PlatformUser staff = platformUsers.saveAndFlush(PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com",
				encoder.encode("not-a-real-password-1"), "Sta", "Ff"));
		Merchant m = payphoneMerchant();
		Transaction t = approved(m, "25.00");
		refunds.create(request(m, t, null));
		drain();
		UUID job = jobs("REFUND").getContent().stream().filter(r -> t.getPublicId().equals(r.transactionPublicId()))
				.findFirst().orElseThrow().publicId();
		jdbc.update("update outbox_jobs set status = 'DEAD' where public_id = ?", job);
		em().clear();

		// A refund job is not "in flight only": retrying a job of a refund that is already final is allowed and harmless
		// (the handler answers DONE without calling the provider).
		assertThat(ops.retry(job, staff.getPublicId()).result()).isEqualTo(AuditResult.OK);
		assertThat(ops.cancel(job, staff.getPublicId()).result()).isEqualTo(AuditResult.OK);
	}

	private jakarta.persistence.EntityManager em() {
		return entityManager;
	}
}
