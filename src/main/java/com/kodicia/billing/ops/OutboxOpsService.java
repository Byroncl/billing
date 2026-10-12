package com.kodicia.billing.ops;

import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobRepository;
import com.kodicia.billing.outbox.OutboxStatus;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import com.kodicia.billing.transactions.service.ChargeJobHandler;
import com.kodicia.billing.transactions.service.LinkInitiationJobHandler;
import com.kodicia.billing.transactions.service.PaymentVerifyJobHandler;
import com.kodicia.billing.transactions.service.RefundJobHandler;
import com.kodicia.billing.transactions.webhook.RefundWebhookJobHandler;
import com.kodicia.billing.transactions.webhook.WebhookJobHandler;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What staff can see and do with the outbox. Reads are plain projections (no entity loading). Every action runs in ONE
 * database transaction that holds the effect AND its audit row, so they commit or roll back together; a refused action is
 * audited too (with its reason) and answered as a 409 by the caller once the transaction committed.
 */
@Service
public class OutboxOpsService {

	/** The job types the platform runs, in the order the summary lists them. */
	public static final List<String> KNOWN_TYPES = List.of(ChargeJobHandler.TYPE, PaymentVerifyJobHandler.TYPE,
			LinkInitiationJobHandler.TYPE, WebhookJobHandler.TYPE, RefundJobHandler.TYPE, RefundWebhookJobHandler.TYPE);

	/**
	 * The job types whose work only makes sense while the transaction is in flight: once it is final a retry could never be
	 * useful. (The webhook is the opposite: it exists BECAUSE the transaction is final.)
	 */
	static final Set<String> IN_FLIGHT_ONLY = Set.of(ChargeJobHandler.TYPE, PaymentVerifyJobHandler.TYPE,
			LinkInitiationJobHandler.TYPE);

	/** One job type of the summary. */
	public record TypeSummary(String type, Map<OutboxStatus, Long> counts, Long oldestDueAgeSeconds) {
	}

	/** The state of the whole outbox at {@code generatedAt}. */
	public record Summary(Instant generatedAt, long deadCount, List<TypeSummary> types) {
	}

	private final OutboxJobRepository jobs;
	private final OutboxOpsQueries queries;
	private final TransactionRepository transactions;
	private final AdminAuditService audit;
	private final Clock clock;

	public OutboxOpsService(OutboxJobRepository jobs, OutboxOpsQueries queries, TransactionRepository transactions,
			AdminAuditService audit, Clock clock) {
		this.jobs = jobs;
		this.queries = queries;
		this.transactions = transactions;
		this.audit = audit;
		this.clock = clock;
	}

	/** Counts by type and status and the age of the oldest due PENDING job per type: two statements. */
	@Transactional(readOnly = true)
	public Summary summary() {
		Instant now = clock.instant();
		Map<String, Map<OutboxStatus, Long>> counts = new TreeMap<>();
		KNOWN_TYPES.forEach(type -> counts.put(type, zeroCounts()));
		long dead = 0;
		for (Object[] row : queries.countsByTypeAndStatus()) {
			OutboxStatus status = (OutboxStatus) row[1];
			long n = ((Number) row[2]).longValue();
			counts.computeIfAbsent((String) row[0], t -> zeroCounts()).put(status, n);
			if (status == OutboxStatus.DEAD) {
				dead += n;
			}
		}
		Map<String, Instant> oldest = new TreeMap<>();
		queries.oldestDuePerType(now).forEach(row -> oldest.put((String) row[0], (Instant) row[1]));
		List<String> order = new ArrayList<>(KNOWN_TYPES);
		counts.keySet().stream().filter(type -> !KNOWN_TYPES.contains(type)).forEach(order::add);
		List<TypeSummary> types = order.stream().map(type -> new TypeSummary(type, counts.get(type),
				oldest.containsKey(type) ? Math.max(0, Duration.between(oldest.get(type), now).toSeconds()) : null)).toList();
		return new Summary(now, dead, types);
	}

	private static Map<OutboxStatus, Long> zeroCounts() {
		Map<OutboxStatus, Long> zero = new EnumMap<>(OutboxStatus.class);
		for (OutboxStatus status : OutboxStatus.values()) {
			zero.put(status, 0L);
		}
		return zero;
	}

	/** A page of jobs with their transaction and tenant: one data statement and one count statement. */
	@Transactional(readOnly = true)
	public Page<OutboxOpsQueries.JobRow> list(OutboxOpsQueries.Filter filter, Pageable pageable) {
		return queries.search(filter, pageable);
	}

	/** @throws OutboxJobNotFoundException for an unknown public id */
	@Transactional(readOnly = true)
	public OutboxOpsQueries.JobRow detail(UUID publicId) {
		return queries.findByPublicId(publicId).orElseThrow(OutboxJobNotFoundException::new);
	}

	/**
	 * Retry (PENDING or DEAD only): a fresh budget, due now. Refused (and audited as refused) for any other state, and for a
	 * CHARGE, VERIFY or INITIATE_LINK job whose transaction is already final.
	 *
	 * @throws OutboxJobNotFoundException for an unknown public id (nothing is audited: there is no target)
	 * @throws OpsConflictException when a worker changed the job meanwhile (nothing happened, nothing is audited)
	 */
	@Transactional
	public OpsActionResult retry(UUID jobPublicId, UUID actorPublicId) {
		OutboxJob job = jobs.findByPublicId(jobPublicId).orElseThrow(OutboxJobNotFoundException::new);
		Long actor = audit.actorId(actorPublicId);
		AuditResult refusal = retryRefusal(job);
		if (refusal != null) {
			return refuse(actor, AdminAction.OUTBOX_RETRY, jobPublicId, refusal);
		}
		job.retryNow(clock.instant());
		save(job);
		audit.record(actor, AdminAction.OUTBOX_RETRY, AuditTargetType.OUTBOX_JOB, jobPublicId, AuditResult.OK);
		return new OpsActionResult(AuditResult.OK);
	}

	/**
	 * Cancel (PENDING or DEAD only): the job ends SKIPPED, terminal. Refused (and audited as refused) for any other state.
	 *
	 * @throws OutboxJobNotFoundException for an unknown public id (nothing is audited: there is no target)
	 * @throws OpsConflictException when a worker changed the job meanwhile (nothing happened, nothing is audited)
	 */
	@Transactional
	public OpsActionResult cancel(UUID jobPublicId, UUID actorPublicId) {
		OutboxJob job = jobs.findByPublicId(jobPublicId).orElseThrow(OutboxJobNotFoundException::new);
		Long actor = audit.actorId(actorPublicId);
		if (job.getStatus() != OutboxStatus.PENDING && job.getStatus() != OutboxStatus.DEAD) {
			return refuse(actor, AdminAction.OUTBOX_CANCEL, jobPublicId, stateRefusal(job.getStatus()));
		}
		job.cancelByStaff(clock.instant());
		save(job);
		audit.record(actor, AdminAction.OUTBOX_CANCEL, AuditTargetType.OUTBOX_JOB, jobPublicId, AuditResult.OK);
		return new OpsActionResult(AuditResult.OK);
	}

	private AuditResult retryRefusal(OutboxJob job) {
		if (job.getStatus() != OutboxStatus.PENDING && job.getStatus() != OutboxStatus.DEAD) {
			return stateRefusal(job.getStatus());
		}
		if (IN_FLIGHT_ONLY.contains(job.getType()) && transactions.findById(job.getAggregateId())
				.map(transaction -> transaction.getStatus().isFinal()).orElse(false)) {
			return AuditResult.TRANSACTION_FINAL;
		}
		return null;
	}

	/** Why a job that is neither PENDING nor DEAD refuses a retry or a cancel: its state, as a finer code than the generic one. */
	private static AuditResult stateRefusal(OutboxStatus status) {
		return switch (status) {
			case DONE -> AuditResult.JOB_DONE;
			case PROCESSING -> AuditResult.JOB_PROCESSING;
			case SKIPPED -> AuditResult.JOB_SKIPPED;
			case PENDING, DEAD -> AuditResult.STATE_NOT_ALLOWED;
		};
	}

	private OpsActionResult refuse(Long actor, AdminAction action, UUID jobPublicId, AuditResult reason) {
		audit.record(actor, action, AuditTargetType.OUTBOX_JOB, jobPublicId, reason);
		return new OpsActionResult(reason);
	}

	/** A worker that claimed the job between the read and this write wins: the optimistic version refuses the write. */
	private void save(OutboxJob job) {
		try {
			jobs.saveAndFlush(job);
		}
		catch (OptimisticLockingFailureException e) {
			throw OpsConflictException.jobChanged();
		}
	}
}
