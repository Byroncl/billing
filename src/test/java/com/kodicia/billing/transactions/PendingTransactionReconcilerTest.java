package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.ChargeJobHandler;
import com.kodicia.billing.transactions.service.PendingTransactionReconciler;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

public class PendingTransactionReconcilerTest extends TransactionsTestSupport {

	@Autowired
	PendingTransactionReconciler reconciler;
	@Autowired
	OutboxService outbox;
	@Autowired
	OutboxJobRepository jobs;

	private Transaction oldPending(Merchant m, String externalId) {
		return seedTransaction(m, externalId, "5.00", TransactionStatus.PENDING, Instant.now().minus(Duration.ofMinutes(30)));
	}

	@Test
	void createsAMissingChargeJobExactlyOnce() {
		Transaction t = oldPending(merchantWithAdapter(), "legacy");
		assertThat(reconciler.reconcile().created()).isEqualTo(1);
		assertThat(reconciler.reconcile().created()).isZero();
		assertThat(jobs.count()).isEqualTo(1);
		OutboxJob job = jobs.findByTypeAndAggregateId(ChargeJobHandler.TYPE, t.getId()).orElseThrow();
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getAttempts()).isZero();
	}

	@Test
	void youngPendingTransactionsAreLeftToTheirOwnJob() {
		Merchant m = merchantWithAdapter();
		seedTransaction(m, "fresh", "5.00", TransactionStatus.PENDING, Instant.now().minus(Duration.ofMinutes(2)));
		assertThat(reconciler.reconcile().created()).isZero();
		assertThat(jobs.count()).isZero();
	}

	@Test
	void settledTransactionsNeedNoJob() {
		Merchant m = merchantWithAdapter();
		seedTransaction(m, "done", "5.00", TransactionStatus.APPROVED, Instant.now().minus(Duration.ofMinutes(30)));
		assertThat(reconciler.reconcile().created()).isZero();
	}

	@Test
	void doneAndSkippedJobsAreNeverRecreated() {
		Merchant m = merchantWithAdapter();
		Transaction done = oldPending(m, "a");
		Transaction skipped = oldPending(m, "b");
		OutboxJob doneJob = outbox.enqueue(ChargeJobHandler.TYPE, done.getId(), null);
		doneJob.claim(Instant.now());
		doneJob.markDone(Instant.now());
		OutboxJob skippedJob = outbox.enqueue(ChargeJobHandler.TYPE, skipped.getId(), null);
		skippedJob.claim(Instant.now());
		skippedJob.markSkipped(Instant.now());
		jobs.saveAllAndFlush(java.util.List.of(doneJob, skippedJob));

		assertThat(reconciler.reconcile().created()).isZero();
		assertThat(jobs.count()).isEqualTo(2);
	}

	@Test
	void anExistingPendingJobIsNotDuplicated() {
		Transaction t = oldPending(merchantWithAdapter(), "c");
		outbox.enqueue(ChargeJobHandler.TYPE, t.getId(), null);
		assertThat(reconciler.reconcile().created()).isZero();
		assertThat(jobs.count()).isEqualTo(1);
	}

	@Test
	void staleProcessingJobsAreRequeuedAsDoubtful() {
		Transaction t = oldPending(merchantWithAdapter(), "d");
		OutboxJob job = outbox.enqueue(ChargeJobHandler.TYPE, t.getId(), null);
		job.claim(Instant.now().minus(Duration.ofHours(1)));
		jobs.saveAndFlush(job);

		assertThat(reconciler.reconcile().requeued()).isEqualTo(1);
		OutboxJob after = jobs.findById(job.getId()).orElseThrow();
		assertThat(after.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(after.isDoubtful()).isTrue();
		assertThat(after.getAttempts()).isZero();
	}
}
