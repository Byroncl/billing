package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.shared.MainProperties;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.webhook.DeliveryOutcome;
import com.kodicia.billing.transactions.webhook.WebhookDelivery;
import com.kodicia.billing.transactions.webhook.WebhookDeliveryCleanup;
import com.kodicia.billing.transactions.webhook.WebhookDeliveryRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.StandardEnvironment;

/** The retention of the webhook delivery log: only rows older than the retention go, the scheduler is off in tests. */
public class WebhookDeliveryRetentionTest extends TransactionsTestSupport {

	@Autowired
	WebhookDeliveryCleanup cleanup;
	@Autowired
	WebhookDeliveryRepository deliveries;
	@Autowired
	ApplicationContext context;

	private WebhookDelivery row(Transaction t, UUID event, int attempt, Instant at) {
		return deliveries.saveAndFlush(WebhookDelivery.create(t.getId(), event, "transaction.approved", attempt,
				DeliveryOutcome.OK, 200, 12, at));
	}

	@Test
	void theRetentionDefaultsToNinetyDays() {
		assertThat(cleanup.retention()).isEqualTo(Duration.ofDays(90));
	}

	@Test
	void cleanupDeletesOnlyTheRowsOlderThanTheRetention() {
		Merchant m = merchantWithAdapter();
		Transaction t = seedTransaction(m, "retention-1", "5.00", TransactionStatus.APPROVED, Instant.now());
		UUID event = UUID.randomUUID();
		Instant now = Instant.now();
		row(t, event, 1, now.minus(Duration.ofDays(120)));
		row(t, event, 2, now.minus(Duration.ofDays(90)).minus(Duration.ofHours(1)));
		WebhookDelivery recent = row(t, event, 3, now.minus(Duration.ofDays(89)));
		WebhookDelivery fresh = row(t, event, 4, now.minusSeconds(60));

		assertThat(cleanup.deleteExpired()).isEqualTo(2);

		List<Long> left = jdbc.queryForList("select id from webhook_deliveries where transaction_id = ? order by id",
				Long.class, t.getId());
		assertThat(left).containsExactly(recent.getId(), fresh.getId());
		assertThat(cleanup.deleteExpired()).as("nothing left to delete").isZero();
	}

	@Test
	void theCleanupSchedulerIsNotCreatedInTestsButTheMainFileTurnsItOnWithNinetyDays() {
		assertThat(context.containsBean("webhookDeliveryCleanupScheduler")).isFalse();
		StandardEnvironment main = MainProperties.environment();
		assertThat(main.getProperty("kodicia.webhooks.deliveries-retention")).isEqualTo("90d");
		assertThat(main.getProperty("kodicia.webhooks.deliveries-cleanup-enabled")).isEqualTo("true");
		assertThat(main.getProperty("kodicia.webhooks.deliveries-cleanup-interval-ms")).isEqualTo("3600000");
		assertThat(context.getEnvironment().getProperty("kodicia.webhooks.deliveries-cleanup-enabled")).isEqualTo("false");
	}
}
