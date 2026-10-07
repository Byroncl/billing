package com.kodicia.billing.transactions;

import static com.kodicia.billing.transactions.EventAsserts.assertEvent;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.reports.domain.Summary;
import com.kodicia.billing.reports.service.ReportRange;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.LimitExceededException;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import com.kodicia.billing.transactions.service.PaymentService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * What a deadline does to an in-flight link transaction, decided in ONE place: a link that was never created is a
 * technical failure (FAILED, LINK_FAILED, LINK_CREATION_FAILED, webhook transaction.failed, report bucket failed), a link
 * that was created and went unpaid is EXPIRED (LINK_TTL_ELAPSED, transaction.expired, bucket expired). Covers both callers
 * (VERIFY handler own deadline: WORKER; outbox safety net: SYSTEM), one event and one webhook, idempotency, quota and reports.
 */
public class LinkDeadlineOutcomeServiceTest extends AdminReportsTestSupport {

	private static final Instant IN = Instant.parse("2026-02-10T15:00:00Z");
	private static final Instant WHEN = NOW.minusSeconds(60);

	@Autowired
	PaymentService payments;
	@Autowired
	TransactionEventRepository events;
	@Autowired
	OutboxJobRepository jobs;

	private List<TransactionEvent> timeline(Transaction t) {
		return events.findByTransactionIdOrderByOccurredAtAscIdAsc(t.getId());
	}

	private List<OutboxJob> webhooks(Transaction t) {
		return jobs.findAll().stream().filter(j -> j.getType().equals("WEBHOOK") && j.getAggregateId().equals(t.getId()))
				.toList();
	}

	private TransactionStatus statusOf(Transaction t) {
		return transactions.findById(t.getId()).orElseThrow().getStatus();
	}

	/** A transaction whose link was never created (the crash between the DB commit and the provider initiation). */
	private Transaction neverCreated(Merchant m, String ext, String amount, Instant at) {
		Transaction t = seedTransaction(m, ext, amount, TransactionStatus.PENDING, at);
		assertThat(t.getPaymentUrl()).isNull();
		return t;
	}

	/** A transaction whose link was created (AWAITING_PAYMENT with its payment URL), still unpaid. */
	private Transaction linkCreated(Merchant m, String ext, String amount, Instant at) {
		Transaction t = seedTransaction(m, ext, amount, TransactionStatus.AWAITING_PAYMENT, at);
		t.recordLink("https://pay.example/" + ext, Instant.now().plusSeconds(600));
		return transactions.saveAndFlush(t);
	}

	// ---------------- the two cases, both callers ----------------

	@Test
	void aLinkNeverCreatedFailsWithLinkCreationFailedForBothDeadlineCallers() {
		Merchant m = merchantWithAdapter();
		for (Source source : List.of(Source.WORKER, Source.SYSTEM)) {
			Transaction t = neverCreated(m, "nc-" + source, "10.00", WHEN);

			assertThat(payments.expireIfInFlight(t.getId(), source)).as(source.name()).isTrue();

			assertThat(statusOf(t)).as(source.name()).isEqualTo(TransactionStatus.FAILED);
			assertThat(timeline(t)).as(source.name()).singleElement().satisfies(e -> assertEvent(e,
					TransactionStatus.PENDING, TransactionStatus.FAILED, EventType.LINK_FAILED,
					ReasonCode.LINK_CREATION_FAILED, source, null));
			assertThat(webhooks(t)).as(source.name()).singleElement()
					.satisfies(j -> assertThat(j.getPayload()).containsEntry("type", "transaction.failed"));
		}
	}

	@Test
	void aLinkCreatedButUnpaidExpiresWithLinkTtlElapsedForBothDeadlineCallers() {
		Merchant m = merchantWithAdapter();
		for (Source source : List.of(Source.WORKER, Source.SYSTEM)) {
			Transaction t = linkCreated(m, "lc-" + source, "10.00", WHEN);

			assertThat(payments.expireIfInFlight(t.getId(), source)).as(source.name()).isTrue();

			assertThat(statusOf(t)).as(source.name()).isEqualTo(TransactionStatus.EXPIRED);
			assertThat(timeline(t)).as(source.name()).singleElement().satisfies(e -> assertEvent(e,
					TransactionStatus.AWAITING_PAYMENT, TransactionStatus.EXPIRED, EventType.EXPIRED,
					ReasonCode.LINK_TTL_ELAPSED, source, null));
			assertThat(webhooks(t)).as(source.name()).singleElement()
					.satisfies(j -> assertThat(j.getPayload()).containsEntry("type", "transaction.expired"));
		}
	}

	@Test
	void aQueuedTransactionNeverGotItsLinkEitherSoItFailsToo() {
		Transaction t = seedTransaction(merchantWithAdapter(), "q", "10.00", TransactionStatus.QUEUED, WHEN);

		assertThat(payments.expireIfInFlight(t.getId(), Source.SYSTEM)).isTrue();

		assertThat(statusOf(t)).isEqualTo(TransactionStatus.FAILED);
		assertThat(timeline(t)).singleElement().satisfies(e -> assertEvent(e, TransactionStatus.QUEUED,
				TransactionStatus.FAILED, EventType.LINK_FAILED, ReasonCode.LINK_CREATION_FAILED, Source.SYSTEM, null));
	}

	// ---------------- exactly once, no-op when final ----------------

	@Test
	void callingTheDeadlineTwiceWritesOneEventAndOneWebhookInEachCase() {
		Merchant m = merchantWithAdapter();
		Transaction never = neverCreated(m, "n", "10.00", WHEN);
		Transaction linked = linkCreated(m, "l", "10.00", WHEN);

		for (Transaction t : List.of(never, linked)) {
			assertThat(payments.expireIfInFlight(t.getId(), Source.WORKER)).isTrue();
			assertThat(payments.expireIfInFlight(t.getId(), Source.WORKER)).isFalse();
			assertThat(payments.expireIfInFlight(t.getId(), Source.SYSTEM)).isFalse();
			assertThat(timeline(t)).hasSize(1);
			assertThat(webhooks(t)).hasSize(1);
		}
	}

	@Test
	void anAlreadyFinalTransactionIsLeftUntouchedByTheDeadline() {
		Merchant m = merchantWithAdapter();
		for (TransactionStatus status : TransactionStatus.FINAL) {
			Transaction t = seedTransaction(m, "f-" + status, "10.00", status, WHEN);

			assertThat(payments.expireIfInFlight(t.getId(), Source.WORKER)).as(status.name()).isFalse();
			assertThat(payments.expireIfInFlight(t.getId(), Source.SYSTEM)).as(status.name()).isFalse();

			assertThat(statusOf(t)).isEqualTo(status);
			assertThat(timeline(t)).as(status.name()).isEmpty();
			assertThat(webhooks(t)).as(status.name()).isEmpty();
		}
	}

	// ---------------- limits ----------------

	@Test
	void bothOutcomesFreeTheirQuota() {
		Merchant m = merchantWithAdapter();
		setLimits(m, null, 1, null);
		Long tenantId = m.tenant().getId();

		Transaction never = neverCreated(m, "n", "5.00", WHEN);
		assertThatThrownBy(() -> enforcer().check(tenantId, BigDecimal.ONE)).isInstanceOf(LimitExceededException.class);
		payments.expireIfInFlight(never.getId(), Source.WORKER);
		assertThat(statusOf(never)).isEqualTo(TransactionStatus.FAILED);
		assertThatCode(() -> enforcer().check(tenantId, BigDecimal.ONE)).doesNotThrowAnyException();

		Transaction linked = linkCreated(m, "l", "5.00", WHEN);
		assertThatThrownBy(() -> enforcer().check(tenantId, BigDecimal.ONE)).isInstanceOf(LimitExceededException.class);
		payments.expireIfInFlight(linked.getId(), Source.WORKER);
		assertThat(statusOf(linked)).isEqualTo(TransactionStatus.EXPIRED);
		assertThatCode(() -> enforcer().check(tenantId, BigDecimal.ONE)).doesNotThrowAnyException();
	}

	// ---------------- report buckets (merchant and admin) ----------------

	@Test
	void theNeverCreatedCountsAsFailedAndTheExpiredAsExpiredInMerchantAndAdminReports() {
		Merchant m = namedMerchant("Mercury Co");
		seedTransaction(m, "a", "10.00", TransactionStatus.APPROVED, IN);
		seedTransaction(m, "d", "4.00", TransactionStatus.DECLINED, IN);
		Transaction never = neverCreated(m, "n", "5.00", IN);
		Transaction linked = linkCreated(m, "l", "6.00", IN);
		ReportRange feb = new ReportRange(FEB_FROM, FEB_TO);
		Long tenantId = m.tenant().getId();

		// In flight: both still pending, rate = 1 / (1 + 1 + 0).
		Summary before = merchantService().summary(tenantId, feb);
		assertThat(before.pending().count()).isEqualTo(2);
		assertThat(before.failed().count()).isZero();
		assertThat(before.expired().count()).isZero();
		assertThat(before.approvalRate()).isEqualByComparingTo("0.5000");

		// The created-but-unpaid link expires: bucket expired, the approval rate does not move.
		payments.expireIfInFlight(linked.getId(), Source.WORKER);
		Summary afterExpired = merchantService().summary(tenantId, feb);
		assertThat(afterExpired.expired().count()).isEqualTo(1);
		assertThat(afterExpired.expired().amount()).isEqualByComparingTo("6.00");
		assertThat(afterExpired.failed().count()).isZero();
		assertThat(afterExpired.approvalRate()).isEqualByComparingTo("0.5000");

		// The never-created link fails: bucket failed (not expired), and the rate is approved / (approved + declined + failed).
		payments.expireIfInFlight(never.getId(), Source.SYSTEM);
		Summary merchant = merchantService().summary(tenantId, feb);
		Summary admin = adminService().summary(m.tenant().getPublicId(), feb);
		for (Summary s : List.of(merchant, admin)) {
			assertThat(s.failed().count()).isEqualTo(1);
			assertThat(s.failed().amount()).isEqualByComparingTo("5.00");
			assertThat(s.expired().count()).isEqualTo(1);
			assertThat(s.expired().amount()).isEqualByComparingTo("6.00");
			assertThat(s.pending().count()).isZero();
			assertThat(s.totalCount()).isEqualTo(4);
			assertThat(s.approvalRate()).isEqualByComparingTo("0.3333");
		}
	}
}
