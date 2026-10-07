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

	public PaymentService(CheckoutSessionRepository sessions, TransactionRepository transactions,
			GatewayResolver gateways, LimitsEnforcer limits, Clock clock, OutboxService outbox,
			TransactionRecorder recorder, TenantLimitLock tenantLock, PaymentGatewayRegistry registry) {
		this.tenantLock = tenantLock;
		this.registry = registry;
		this.recorder = recorder;
		this.sessions = sessions;
		this.transactions = transactions;
		this.gateways = gateways;
		this.limits = limits;
		this.clock = clock;
		this.outbox = outbox;
	}

	/** A freshly created PENDING transaction with the gateway it must be charged on. */
	public record Opened(Transaction transaction, TenantGateway gateway) {
	}

	/** A transaction with the gateway and session public id needed to render it. */
	public record Detail(Transaction transaction, TenantGateway gateway, UUID checkoutSessionPublicId) {
	}

	/**
	 * In ONE database transaction: re-checks session state, gateway availability (409) and limits (422), creates
	 * the PENDING transaction, marks the session COMPLETED and queues its CHARGE job.
	 *
	 * @throws CheckoutSessionGoneException when the session is no longer open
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
		Transaction created = Transaction.create(session.getTenantId(), gateway.getId(), session.getId(),
				session.getExternalId(), session.getAmount(), session.getDescription(), session.getMetadata(),
				clock.instant());
		PaymentGatewayAdapter linkAdapter = registry.find(gateway.getGateway().getCode())
				.filter(a -> a.flow() == GatewayFlow.LINK).orElse(null);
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
		else {
			Instant now = clock.instant();
			Instant deadline = now.plus(linkAdapter.linkTtl()).plus(PaymentVerifyJobHandler.GRACE)
					.plus(PaymentVerifyJobHandler.DEADLINE_SLACK);
			outbox.enqueue(PaymentVerifyJobHandler.TYPE, transaction.getId(), null, 1,
					PaymentVerifyJobHandler.FIRST_DELAY, deadline);
		}
		return new Opened(transaction, gateway);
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
		Transaction transaction = transactions.findById(transactionId).orElseThrow(TransactionNotFoundException::new);
		if (!transaction.getStatus().canTransitionTo(TransactionStatus.AWAITING_PAYMENT)) {
			return false;
		}
		transaction.recordLink(url, expiresAt);
		return recorder.transition(transaction, EventType.LINK_CREATED, null, Source.WIDGET, null, null);
	}

	/**
	 * The payment link could not be created: fails an in-flight transaction (event LINK_FAILED, reason
	 * LINK_CREATION_FAILED, source WIDGET; webhook queued in the same DB transaction) and withdraws its VERIFY job when
	 * no worker took it yet (a job that is already running finds the transaction settled and just finishes).
	 */
	@Transactional
	public boolean failInitiation(Long transactionId) {
		Transaction transaction = transactions.findById(transactionId).orElseThrow(TransactionNotFoundException::new);
		boolean applied = recorder.transition(transaction, EventType.LINK_FAILED, ReasonCode.LINK_CREATION_FAILED,
				Source.WIDGET, null, null);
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
