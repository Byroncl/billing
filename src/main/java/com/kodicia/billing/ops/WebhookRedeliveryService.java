package com.kodicia.billing.ops;

import com.kodicia.billing.observability.KodiciaMetrics;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import com.kodicia.billing.transactions.webhook.DeliveryOutcome;
import com.kodicia.billing.transactions.webhook.WebhookDelivery;
import com.kodicia.billing.transactions.webhook.WebhookDeliveryRepository;
import com.kodicia.billing.transactions.webhook.WebhookJobHandler;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The delivery views and the redelivery of a transaction's webhook, for a merchant (its own transactions only) and for staff
 * (any transaction, audited).
 *
 * <p>A redelivery REUSES the transaction's WEBHOOK job ({@code outbox_jobs} is unique per type and aggregate): allowed only
 * when the transaction is in a final status and the job is DONE or DEAD. It resets the job (attempts 0, due now), so the
 * worker sends the SAME event id again, with a new timestamp and signature, and the delivery log keeps counting its attempts.
 *
 * <p>Limit: at most {@link #MAX_PER_WINDOW} accepted redeliveries per transaction in any {@link #WINDOW}. They are counted from
 * the times recorded in the job's own payload (see {@link OutboxJob#resetForRedelivery}), not from the delivery log or the
 * audit table: the log has one row per ATTEMPT and no marker that tells a redelivery from an automatic retry, and the audit
 * trail never sees merchant redeliveries. The count is therefore the same for merchant and staff and needs no migration.
 * The job is optimistically locked, so two requests racing for the same job cannot both be accepted.
 *
 * <p>Every method is one database transaction. The staff variant writes its audit row in that same transaction, for refusals
 * too (the caller turns a refusal into the 409 after the commit).
 */
@Service
public class WebhookRedeliveryService {

	/** Redeliveries allowed per transaction in one {@link #WINDOW}. */
	public static final int MAX_PER_WINDOW = 5;
	/** The sliding window of the limit. */
	public static final Duration WINDOW = Duration.ofHours(24);

	/** One delivery attempt as the support views show it. */
	public record Delivery(UUID eventId, int attemptNo, String eventType, DeliveryOutcome outcome, Integer httpStatus,
			int durationMs, Instant occurredAt) {
	}

	/** The most recent attempts of one transaction, oldest first. */
	public record Deliveries(UUID transactionPublicId, List<Delivery> attempts) {
	}

	/** What a redelivery request decided; {@code eventId} is set only when it was accepted. */
	public record Redelivery(AuditResult result, UUID transactionPublicId, UUID eventId) {

		public boolean ok() {
			return result == AuditResult.OK;
		}
	}

	private final TransactionRepository transactions;
	private final OutboxJobRepository jobs;
	private final WebhookDeliveryRepository deliveries;
	private final AdminAuditService audit;
	private final Clock clock;

	public WebhookRedeliveryService(TransactionRepository transactions, OutboxJobRepository jobs,
			WebhookDeliveryRepository deliveries, AdminAuditService audit, Clock clock) {
		this.transactions = transactions;
		this.jobs = jobs;
		this.deliveries = deliveries;
		this.audit = audit;
		this.clock = clock;
	}

	/**
	 * The delivery attempts of a transaction, oldest first (at most the most recent 200). A null {@code tenantId} is staff (any
	 * tenant); otherwise a transaction of another tenant is as unknown as a missing one.
	 *
	 * @throws TransactionNotFoundException when it does not exist (or belongs to another tenant)
	 */
	@Transactional(readOnly = true)
	public Deliveries deliveries(Long tenantId, UUID transactionPublicId) {
		Transaction t = find(tenantId, transactionPublicId);
		List<Delivery> attempts = new ArrayList<>(deliveries.findTop200ByTransactionIdOrderByOccurredAtDescIdDesc(t.getId())
				.stream().map(WebhookRedeliveryService::delivery).toList());
		Collections.reverse(attempts);
		return new Deliveries(t.getPublicId(), attempts);
	}

	/**
	 * A merchant asks for its own transaction's webhook to be delivered again. Nothing is audited (merchant redeliveries are
	 * visible as attempts in the delivery log once the worker sends).
	 *
	 * @throws TransactionNotFoundException when it does not exist or belongs to another tenant
	 * @throws OpsConflictException when a worker changed the job meanwhile (nothing happened)
	 */
	@Transactional
	public Redelivery redeliverForTenant(Long tenantId, UUID transactionPublicId) {
		Transaction t = find(tenantId, transactionPublicId);
		return attempt(t);
	}

	/**
	 * Staff ask for any transaction's webhook to be delivered again; one audit row (action, transaction, fixed result code) in
	 * the same transaction, also when the request is refused.
	 *
	 * @throws TransactionNotFoundException for an unknown transaction (nothing is audited: there is no target)
	 * @throws OpsConflictException when a worker changed the job meanwhile (nothing happened, nothing is audited)
	 */
	@Transactional
	public Redelivery redeliverByStaff(UUID actorPublicId, UUID transactionPublicId) {
		Transaction t = find(null, transactionPublicId);
		Long actor = audit.actorId(actorPublicId);
		Redelivery result = attempt(t);
		audit.record(actor, AdminAction.WEBHOOK_REDELIVER, AuditTargetType.TRANSACTION, t.getPublicId(), result.result());
		return result;
	}

	private Transaction find(Long tenantId, UUID publicId) {
		return (tenantId == null ? transactions.findByPublicId(publicId)
				: transactions.findByPublicIdAndTenantId(publicId, tenantId)).orElseThrow(TransactionNotFoundException::new);
	}

	/** The rules, in order: final transaction, a job that finished, the limit; then the reset. */
	private Redelivery attempt(Transaction t) {
		if (!t.getStatus().isFinal()) {
			return refused(t, AuditResult.TRANSACTION_NOT_FINAL);
		}
		OutboxJob job = jobs.findByTypeAndAggregateId(WebhookJobHandler.TYPE, t.getId()).orElse(null);
		if (job == null) {
			return refused(t, AuditResult.NO_WEBHOOK_JOB);
		}
		if (job.getStatus() == OutboxStatus.SKIPPED) {
			return refused(t, AuditResult.JOB_SKIPPED);
		}
		if (job.getStatus() == OutboxStatus.PENDING || job.getStatus() == OutboxStatus.PROCESSING) {
			return refused(t, AuditResult.JOB_IN_FLIGHT);
		}
		Instant now = clock.instant();
		if (job.redeliveriesSince(now.minus(WINDOW)) >= MAX_PER_WINDOW) {
			return refused(t, AuditResult.RATE_LIMITED);
		}
		job.resetForRedelivery(now, WINDOW);
		try {
			jobs.saveAndFlush(job);
		}
		catch (OptimisticLockingFailureException e) {
			throw OpsConflictException.jobChanged();
		}
		KodiciaMetrics.webhookRedelivery();
		return new Redelivery(AuditResult.OK, t.getPublicId(), UUID.fromString((String) job.getPayload().get("eventId")));
	}

	private static Redelivery refused(Transaction t, AuditResult reason) {
		return new Redelivery(reason, t.getPublicId(), null);
	}

	private static Delivery delivery(WebhookDelivery d) {
		return new Delivery(d.getEventId(), d.getAttemptNo(), d.getEventType(), d.getOutcome(), d.getHttpStatus(),
				d.getDurationMs(), d.getOccurredAt());
	}
}
