package com.kodicia.billing.ops;

import com.kodicia.billing.observability.KodiciaMetrics;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundNotFoundException;
import com.kodicia.billing.transactions.repository.RefundRepository;
import com.kodicia.billing.transactions.webhook.RefundWebhookDelivery;
import com.kodicia.billing.transactions.webhook.RefundWebhookDeliveryRepository;
import com.kodicia.billing.transactions.webhook.RefundWebhookJobHandler;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The staff views and the redelivery of a refund's webhook ({@code refund.completed} / {@code refund.failed}); the refund
 * counterpart of {@link WebhookRedeliveryService}, with the same rules and the same constants ({@link
 * WebhookRedeliveryService#MAX_PER_WINDOW} per {@link WebhookRedeliveryService#WINDOW}, counted from the job payload).
 *
 * <p>A redelivery REUSES the refund's REFUND_WEBHOOK job (unique per type and aggregate): allowed only when the job is DONE or DEAD.
 * A refund that is not final has no job at all, and a skipped job cannot be delivered again; both are {@code STATE_NOT_ALLOWED}
 * (the result codes of the audit table are unchanged here). The job is optimistically locked, so two requests racing for the
 * same job cannot both be accepted. Staff only: there is no merchant variant. Every method is one database transaction and the
 * audit row (target type REFUND) is written in it, for refusals too (the caller turns a refusal into the 409 after the commit).
 */
@Service
public class RefundWebhookRedeliveryService {

	/** One delivery attempt as the support view shows it. */
	public record Delivery(UUID eventId, int attemptNo, String eventType,
			com.kodicia.billing.transactions.webhook.DeliveryOutcome outcome, Integer httpStatus, int durationMs,
			Instant occurredAt) {
	}

	/** The most recent attempts of one refund, oldest first. */
	public record Deliveries(UUID refundPublicId, List<Delivery> attempts) {
	}

	/** What a redelivery request decided; {@code eventId} is set only when it was accepted. */
	public record Redelivery(AuditResult result, UUID refundPublicId, UUID eventId) {

		public boolean ok() {
			return result == AuditResult.OK;
		}
	}

	private final RefundRepository refunds;
	private final OutboxJobRepository jobs;
	private final RefundWebhookDeliveryRepository deliveries;
	private final AdminAuditService audit;
	private final Clock clock;

	public RefundWebhookRedeliveryService(RefundRepository refunds, OutboxJobRepository jobs,
			RefundWebhookDeliveryRepository deliveries, AdminAuditService audit, Clock clock) {
		this.refunds = refunds;
		this.jobs = jobs;
		this.deliveries = deliveries;
		this.audit = audit;
		this.clock = clock;
	}

	/**
	 * The delivery attempts of a refund of any tenant, oldest first (at most the most recent 200).
	 *
	 * @throws RefundNotFoundException when the refund does not exist
	 */
	@Transactional(readOnly = true)
	public Deliveries deliveries(UUID refundPublicId) {
		Refund refund = find(refundPublicId);
		List<Delivery> attempts = new ArrayList<>(deliveries.findTop200ByRefundIdOrderByOccurredAtDescIdDesc(refund.getId())
				.stream().map(RefundWebhookRedeliveryService::delivery).toList());
		Collections.reverse(attempts);
		return new Deliveries(refund.getPublicId(), attempts);
	}

	/**
	 * Staff ask for a refund's webhook to be delivered again; one audit row (action, refund, fixed result code) in the same
	 * transaction, also when the request is refused.
	 *
	 * @throws RefundNotFoundException for an unknown refund (nothing is audited: there is no target)
	 * @throws OpsConflictException when a worker changed the job meanwhile (nothing happened, nothing is audited)
	 */
	@Transactional
	public Redelivery redeliverByStaff(UUID actorPublicId, UUID refundPublicId) {
		Refund refund = find(refundPublicId);
		Long actor = audit.actorId(actorPublicId);
		Redelivery result = attempt(refund);
		audit.record(actor, AdminAction.WEBHOOK_REDELIVER, AuditTargetType.REFUND, refund.getPublicId(), result.result());
		return result;
	}

	private Refund find(UUID publicId) {
		return refunds.findByPublicId(publicId).orElseThrow(RefundNotFoundException::new);
	}

	/** The rules, in order: a final refund, a job that exists and was not skipped, a job that finished, the limit; then the reset. */
	private Redelivery attempt(Refund refund) {
		OutboxJob job = jobs.findByTypeAndAggregateId(RefundWebhookJobHandler.TYPE, refund.getId()).orElse(null);
		if (!refund.getStatus().isFinal()) {
			return refused(refund, AuditResult.REFUND_NOT_FINAL);
		}
		if (job == null) {
			return refused(refund, AuditResult.NO_WEBHOOK_JOB);
		}
		if (job.getStatus() == OutboxStatus.SKIPPED) {
			return refused(refund, AuditResult.JOB_SKIPPED);
		}
		if (job.getStatus() == OutboxStatus.PENDING || job.getStatus() == OutboxStatus.PROCESSING) {
			return refused(refund, AuditResult.JOB_IN_FLIGHT);
		}
		Instant now = clock.instant();
		if (job.redeliveriesSince(now.minus(WebhookRedeliveryService.WINDOW)) >= WebhookRedeliveryService.MAX_PER_WINDOW) {
			return refused(refund, AuditResult.RATE_LIMITED);
		}
		job.resetForRedelivery(now, WebhookRedeliveryService.WINDOW);
		try {
			jobs.saveAndFlush(job);
		}
		catch (OptimisticLockingFailureException e) {
			throw OpsConflictException.jobChanged();
		}
		KodiciaMetrics.webhookRedelivery();
		return new Redelivery(AuditResult.OK, refund.getPublicId(), UUID.fromString((String) job.getPayload().get("eventId")));
	}

	private static Redelivery refused(Refund refund, AuditResult reason) {
		return new Redelivery(reason, refund.getPublicId(), null);
	}

	private static Delivery delivery(RefundWebhookDelivery d) {
		return new Delivery(d.getEventId(), d.getAttemptNo(), d.getEventType(), d.getOutcome(), d.getHttpStatus(),
				d.getDurationMs(), d.getOccurredAt());
	}
}
