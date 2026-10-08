package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.ClientReferences;
import com.kodicia.billing.transactions.adapter.GatewayFlow;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.CheckoutSessionGoneException;
import com.kodicia.billing.transactions.domain.DeadlineOutcome;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.dto.QueueInfo;
import com.kodicia.billing.transactions.dto.TransactionFilter;
import com.kodicia.billing.transactions.repository.CheckoutSessionRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import com.kodicia.billing.transactions.repository.TransactionSpecifications;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentService {

	private final CheckoutSessionRepository sessions;
	private final TransactionRepository transactions;
	private final GatewayResolver gateways;
	private final LimitsEnforcer limits;
	private final Clock clock;
	private final OutboxService outbox;
	private final TransactionRecorder recorder;
	private final TenantLimitLock tenantLock;
	private final PaymentGatewayRegistry registry;
	private final LinkQueue queue;

	public PaymentService(CheckoutSessionRepository sessions, TransactionRepository transactions,
			GatewayResolver gateways, LimitsEnforcer limits, Clock clock, OutboxService outbox,
			TransactionRecorder recorder, TenantLimitLock tenantLock, PaymentGatewayRegistry registry,
			LinkQueue queue) {
		this.tenantLock = tenantLock;
		this.registry = registry;
		this.queue = queue;
		this.recorder = recorder;
		this.sessions = sessions;
		this.transactions = transactions;
		this.gateways = gateways;
		this.limits = limits;
		this.clock = clock;
		this.outbox = outbox;
	}

	/**
	 * A freshly created transaction with the gateway it must be charged on. {@code queue} is null for every transaction that is
	 * handled as before; it is set when the transaction was stored QUEUED because its link must wait for a slot (the link is then
	 * created later by the INITIATE_LINK job, never by the caller).
	 */
	public record Opened(Transaction transaction, TenantGateway gateway, QueueInfo queue) {

		public Opened(Transaction transaction, TenantGateway gateway) {
			this(transaction, gateway, null);
		}
	}

	/** A transaction with the gateway and session public id needed to render it. */
	public record Detail(Transaction transaction, TenantGateway gateway, UUID checkoutSessionPublicId) {
	}

	/**
	 * In ONE database transaction: re-checks session state, gateway availability (409) and limits (422), reserves the
	 * link slot of a gateway with a budget (503 when the queue is too long), creates the PENDING transaction (QUEUED
	 * when its link must wait for the slot), marks the session COMPLETED and queues its CHARGE, or VERIFY (and
	 * INITIATE_LINK), jobs.
	 *
	 * @throws CheckoutSessionGoneException when the session is no longer open
	 * @throws com.kodicia.billing.transactions.domain.ProviderBusyException when the link queue wait would exceed the maximum
	 */
	@Transactional
	public Opened open(Long sessionId) {
		// Tenant lock first (the tenant id is read as a plain value so the session entity is not loaded yet): the
		// session is read only after the lock, so a payment that waited sees the state the previous one committed.
		tenantLock.acquire(sessions.findTenantIdById(sessionId).orElseThrow(CheckoutSessionGoneException::new));
		CheckoutSession session = sessions.findById(sessionId).orElseThrow(CheckoutSessionGoneException::new);
		if (!session.isOpenAt(clock.instant())) {
			throw new CheckoutSessionGoneException();
		}
		TenantGateway gateway = gateways.requireUsable(session.getTenantGatewayId(), session.getTenantId());
		limits.check(session.getTenantId(), session.getAmount());
		PaymentGatewayAdapter linkAdapter = registry.find(gateway.getGateway().getCode())
				.filter(a -> a.flow() == GatewayFlow.LINK).orElse(null);
		// Link creation queue: the slot is reserved here, inside this transaction and AFTER the tenant lock (lock order: tenant,
		// then the gateway's rate state row). An adapter without a budget reserves nothing; a wait over the provider's maximum
		// throws ProviderBusyException before anything below is written, so the whole transaction (and the slot) rolls back.
		LinkQueue.Reservation reservation = linkAdapter == null ? LinkQueue.Reservation.NONE
				: queue.reserve(gateway.getId(), linkAdapter.rateLimits(), clock.instant());
		Transaction created = reservation.queued()
				? Transaction.create(session.getTenantId(), gateway.getId(), session.getId(), session.getExternalId(),
						session.getAmount(), session.getDescription(), session.getMetadata(), clock.instant(),
						reservation.slot())
				: Transaction.create(session.getTenantId(), gateway.getId(), session.getId(), session.getExternalId(),
						session.getAmount(), session.getDescription(), session.getMetadata(), clock.instant());
		if (linkAdapter != null) {
			created.assignGatewayClientRef(newClientRef(linkAdapter));
		}
		Transaction transaction = transactions.save(created);
		session.complete(clock.instant());
		sessions.saveAndFlush(session);
		transactions.flush();
		recorder.recordCreated(transaction, Source.WIDGET);
		// Same database transaction: the job exists if and only if the PENDING transaction does.
		if (linkAdapter == null) {
			outbox.enqueue(ChargeJobHandler.TYPE, transaction.getId(), null);
		}
		else if (reservation.queued()) {
			return new Opened(transaction, gateway, queueLink(transaction, reservation.slot(), linkAdapter));
		}
		else {
			Instant now = clock.instant();
			outbox.enqueue(PaymentVerifyJobHandler.TYPE, transaction.getId(), null, 1,
					PaymentVerifyJobHandler.FIRST_DELAY, PaymentVerifyJobHandler.outboxDeadline(now, linkAdapter));
		}
		return new Opened(transaction, gateway);
	}

	/**
	 * The link must wait for its slot: PENDING becomes QUEUED (event LINK_QUEUED, source WIDGET), the INITIATE_LINK job is
	 * scheduled at the slot and the VERIFY job so its first run follows the link creation. Both jobs end at the same
	 * deadline, counted from the SLOT plus the link TTL (not from the pay), so the queue wait never eats into the link's life; a
	 * deadline hit on a transaction that is still QUEUED fails it (LINK_FAILED, LINK_CREATION_FAILED). Same database
	 * transaction as the pay: the jobs exist if and only if the QUEUED transaction does.
	 */
	private QueueInfo queueLink(Transaction transaction, Instant slot, PaymentGatewayAdapter adapter) {
		recorder.transition(transaction, EventType.LINK_QUEUED, null, Source.WIDGET, null, null);
		Instant deadline = PaymentVerifyJobHandler.outboxDeadline(slot, adapter);
		outbox.enqueueAt(LinkInitiationJobHandler.TYPE, transaction.getId(), null, 1, slot, deadline);
		outbox.enqueueAt(PaymentVerifyJobHandler.TYPE, transaction.getId(), null, 1,
				slot.plus(PaymentVerifyJobHandler.FIRST_DELAY), deadline);
		return queue.describe(transaction, clock.instant());
	}

	/**
	 * The provider rate limited the link creation of a transaction that was just opened (the synchronous path): instead of failing
	 * the customer, the PENDING transaction becomes QUEUED (event LINK_QUEUED, source WIDGET), takes a new slot from the gateway's
	 * queue no earlier than {@link LinkBackoff#FIRST} from now (so later pays queue behind it) and its INITIATE_LINK job is scheduled
	 * at that slot (its payload remembers that one rate limit already happened, so the next backoff step is 60 s). The deadline is
	 * counted from the slot like any queued transaction. One short database transaction, after the pay's own transaction committed
	 * and outside the provider call; takes only the gateway row, never the tenant lock. The VERIFY job created at pay time stays.
	 *
	 * @return where the transaction stands in the queue, or null when it can no longer be queued (it is no longer PENDING)
	 */
	@Transactional
	public QueueInfo queueAfterRateLimit(Long transactionId, PaymentGatewayAdapter adapter) {
		Transaction transaction = transactions.findById(transactionId).orElseThrow(TransactionNotFoundException::new);
		if (!recorder.transition(transaction, EventType.LINK_QUEUED, null, Source.WIDGET, null, null)) {
			return null;
		}
		Instant now = clock.instant();
		Long gatewayId = transaction.getTenantGatewayId();
		Instant slot = queue.rescheduleAfterRateLimit(gatewayId, transactionId, adapter.rateLimits(), now,
				LinkBackoff.afterRateLimit(0));
		outbox.enqueueAt(LinkInitiationJobHandler.TYPE, transactionId, Map.of(LinkInitiationJobHandler.RATE_LIMITED_BEFORE, 1), 1,
				slot, PaymentVerifyJobHandler.outboxDeadline(slot, adapter));
		return queue.describe(gatewayId, transactionId, slot, now);
	}

	/**
	 * A short reference no other transaction uses (a collision is astronomically rare, but is retried), of the length
	 * the adapter declares. A LINK transaction is always located through its reference, so a LINK adapter that declares
	 * none gets {@link PaymentGatewayAdapter#DEFAULT_CLIENT_REFERENCE_LENGTH}.
	 */
	private String newClientRef(PaymentGatewayAdapter adapter) {
		int length = adapter.clientReferenceLength() > 0 ? adapter.clientReferenceLength()
				: PaymentGatewayAdapter.DEFAULT_CLIENT_REFERENCE_LENGTH;
		if (length > PaymentGatewayAdapter.MAX_CLIENT_REFERENCE_LENGTH) {
			throw new IllegalStateException("Gateway " + adapter.code() + " declares a client reference of " + length
					+ " characters; the stored column holds at most " + PaymentGatewayAdapter.MAX_CLIENT_REFERENCE_LENGTH);
		}
		for (int i = 0; i < 5; i++) {
			String ref = ClientReferences.generate(length);
			if (!transactions.existsByGatewayClientRef(ref)) {
				return ref;
			}
		}
		throw new IllegalStateException("Could not generate a unique gateway client reference");
	}

	/**
	 * The payment link exists: stores it and moves the transaction to AWAITING_PAYMENT (event LINK_CREATED, source WIDGET:
	 * the widget's own pay request creates the link). Own short transaction. Refused (nothing stored, false) when the
	 * transaction can no longer move there: already settled or already linked.
	 */
	@Transactional
	public boolean recordLink(Long transactionId, String url, Instant expiresAt) {
		return recordLink(transactionId, url, expiresAt, Source.WIDGET);
	}

	/**
	 * As {@link #recordLink(Long, String, Instant)} with the given source: WORKER when the INITIATE_LINK job created the link of
	 * a QUEUED transaction (QUEUED moves to AWAITING_PAYMENT the same way PENDING does).
	 */
	@Transactional
	public boolean recordLink(Long transactionId, String url, Instant expiresAt, Source source) {
		Transaction transaction = transactions.findById(transactionId).orElseThrow(TransactionNotFoundException::new);
		if (!transaction.getStatus().canTransitionTo(TransactionStatus.AWAITING_PAYMENT)) {
			return false;
		}
		transaction.recordLink(url, expiresAt);
		return recorder.transition(transaction, EventType.LINK_CREATED, null, source, null, null);
	}

	/**
	 * The payment link could not be created: fails an in-flight transaction (event LINK_FAILED, reason
	 * LINK_CREATION_FAILED, source WIDGET; webhook queued in the same DB transaction) and withdraws its VERIFY job when
	 * no worker took it yet (a job that is already running finds the transaction settled and just finishes).
	 */
	@Transactional
	public boolean failInitiation(Long transactionId) {
		return failInitiation(transactionId, Source.WIDGET);
	}

	/** As {@link #failInitiation(Long)} with the given source (WORKER when the INITIATE_LINK job could not create the link). */
	@Transactional
	public boolean failInitiation(Long transactionId, Source source) {
		Transaction transaction = transactions.findById(transactionId).orElseThrow(TransactionNotFoundException::new);
		boolean applied = recorder.transition(transaction, EventType.LINK_FAILED, ReasonCode.LINK_CREATION_FAILED,
				source, null, null);
		outbox.cancelPending(PaymentVerifyJobHandler.TYPE, transactionId);
		return applied;
	}

	/**
	 * Maps an adapter result onto the transaction in its own short DB transaction (never around the external call), with
	 * the source WORKER (the outbox jobs). The transition table decides: a result is applied only from a status that may
	 * move to it, so it can never be applied twice.
	 *
	 * @return true when the result was applied, false when it was refused (the transaction was already settled)
	 * @throws org.springframework.orm.ObjectOptimisticLockingFailureException on a concurrent modification
	 */
	@Transactional
	public boolean applyResult(Long transactionId, ChargeResult result) {
		return applyResult(transactionId, result, Source.WORKER);
	}

	/** As {@link #applyResult(Long, ChargeResult)} with the given source (PROVIDER_QUERY for an on-demand check). */
	@Transactional
	public boolean applyResult(Long transactionId, ChargeResult result, Source source) {
		Transaction transaction = transactions.findById(transactionId).orElseThrow(TransactionNotFoundException::new);
		EventType type;
		ReasonCode reason;
		switch (result.outcome()) {
			case APPROVED -> {
				type = EventType.APPROVED;
				reason = ReasonCode.PROVIDER_APPROVED;
			}
			case DECLINED -> {
				type = EventType.DECLINED;
				reason = ReasonCode.PROVIDER_DECLINED;
			}
			case CANCELED -> {
				type = EventType.CANCELED;
				reason = ReasonCode.PROVIDER_CANCELED;
			}
			case FAILED -> {
				type = EventType.FAILED;
				reason = ReasonCode.PROVIDER_FAILED;
			}
			default -> throw new IllegalStateException("Unknown outcome " + result.outcome());
		}
		return recorder.transition(transaction, type, reason, source, result.providerStatus(),
				result.gatewayReference());
	}

	/**
	 * Our own deadline passed without a payment: finalizes an in-flight transaction as {@link DeadlineOutcome#of}
	 * decides, the one rule for every caller. A link that was created and went unpaid becomes EXPIRED (reason
	 * LINK_TTL_ELAPSED); a link that was never created becomes FAILED (event LINK_FAILED, reason LINK_CREATION_FAILED). The
	 * VERIFY job's own deadline check uses source WORKER; the outbox deadline safety net uses SYSTEM. The name is kept for the
	 * common case; a no-op (already final) writes nothing.
	 */
	@Transactional
	public boolean expireIfInFlight(Long transactionId, Source source) {
		Transaction transaction = transactions.findById(transactionId).orElseThrow(TransactionNotFoundException::new);
		DeadlineOutcome outcome = DeadlineOutcome.of(transaction);
		return recorder.transition(transaction, outcome.eventType(), outcome.reasonCode(), source, null, null);
	}

	/**
	 * The charge attempts ran out: an in-flight transaction becomes FAILED with no gateway reference (reason
	 * ATTEMPTS_EXHAUSTED, source SYSTEM: the outbox exhaustion hook, not a run of the job).
	 */
	@Transactional
	public boolean failIfPending(Long transactionId) {
		Transaction transaction = transactions.findById(transactionId).orElseThrow(TransactionNotFoundException::new);
		return recorder.transition(transaction, EventType.FAILED, ReasonCode.ATTEMPTS_EXHAUSTED, Source.SYSTEM, null,
				null);
	}

	@Transactional(readOnly = true)
	public Detail get(Long tenantId, UUID publicId) {
		Transaction t = transactions.findByPublicIdAndTenantId(publicId, tenantId)
				.orElseThrow(TransactionNotFoundException::new);
		return details(List.of(t)).get(0);
	}

	@Transactional(readOnly = true)
	public Page<Detail> search(Long tenantId, TransactionFilter filter, Pageable pageable) {
		Page<Transaction> page = transactions.findAll(TransactionSpecifications.from(tenantId, filter), pageable);
		List<Detail> details = details(page.getContent());
		Map<Long, Detail> byId = details.stream()
				.collect(Collectors.toMap(d -> d.transaction().getId(), d -> d));
		return page.map(t -> byId.get(t.getId()));
	}

	private List<Detail> details(List<Transaction> list) {
		Map<Long, TenantGateway> gatewayById = gateways
				.byIds(list.stream().map(Transaction::getTenantGatewayId).collect(Collectors.toSet()));
		Set<Long> sessionIds = list.stream().map(Transaction::getCheckoutSessionId).collect(Collectors.toSet());
		Map<Long, UUID> sessionPublicIds = new HashMap<>();
		sessions.findAllById(sessionIds).forEach(s -> sessionPublicIds.put(s.getId(), s.getPublicId()));
		return list.stream().map(t -> new Detail(t, gatewayById.get(t.getTenantGatewayId()),
				sessionPublicIds.get(t.getCheckoutSessionId()))).toList();
	}
}
