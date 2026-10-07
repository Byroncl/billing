package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.service.PaymentService;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The CHARGE job is written together with the PENDING transaction (rollback atomicity: ChargeCommittedFlowTest). */
public class PaymentServiceOutboxTest extends TransactionsTestSupport {

	@Autowired
	PaymentService payments;
	@Autowired
	OutboxJobRepository jobs;

	@Test
	void openCreatesThePendingTransactionAndItsChargeJobTogether() {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "15.00");
		Transaction t = payments.open(s.session().getId()).transaction();

		OutboxJob job = jobs.findByTypeAndAggregateId("CHARGE", t.getId()).orElseThrow();
		assertThat(job.getStatus()).isEqualTo(OutboxStatus.PENDING);
		assertThat(job.getAttempts()).isZero();
		assertThat(job.getMaxAttempts()).isEqualTo(8);
		assertThat(job.getPayload()).as("no sensitive data in the payload").isNull();
		assertThat(job.getNextAttemptAt()).isBetween(Instant.now().minus(Duration.ofMinutes(1)),
				Instant.now().plus(Duration.ofMinutes(1)));
		assertThat(jobs.count()).isEqualTo(1);
	}

	@Test
	void aRejectedOpenQueuesNothing() {
		Merchant m = merchantWithAdapter();
		Seeded s = seedOpenSession(m, "50.00");
		setLimits(m, "10.00", null, null);
		assertThatThrownBy(() -> payments.open(s.session().getId())).isInstanceOf(RuntimeException.class);
		assertThat(jobs.count()).isZero();
	}
}
