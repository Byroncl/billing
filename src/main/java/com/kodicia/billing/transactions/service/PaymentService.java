package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.CheckoutSessionGoneException;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.dto.TransactionFilter;
import com.kodicia.billing.transactions.repository.CheckoutSessionRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import com.kodicia.billing.transactions.repository.TransactionSpecifications;
import com.kodicia.billing.transactions.webhook.WebhookEnqueuer;
import java.time.Clock;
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
	private final WebhookEnqueuer webhooks;
	private final TenantLimitLock tenantLock;

	public PaymentService(CheckoutSessionRepository sessions, TransactionRepository transactions,
			GatewayResolver gateways, LimitsEnforcer limits, Clock clock, OutboxService outbox,
			WebhookEnqueuer webhooks, TenantLimitLock tenantLock) {
		this.tenantLock = tenantLock;
		this.webhooks = webhooks;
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
		Transaction transaction = transactions.save(Transaction.create(session.getTenantId(), gateway.getId(),
				session.getId(), session.getExternalId(), session.getAmount(), session.getDescription(),
				session.getMetadata(), clock.instant()));
		session.complete(clock.instant());
		sessions.saveAndFlush(session);
		transactions.flush();
		// Same database transaction: the charge job exists if and only if the PENDING transaction does.
		outbox.enqueue(ChargeJobHandler.TYPE, transaction.getId(), null);
		return new Opened(transaction, gateway);
	}

	/**
	 * Maps an adapter result onto the transaction in its own short DB transaction (never around the external call).
	 * Applied only from PENDING, so a result can never be applied twice.
	 *
	 * @return true when the result was applied, false when the transaction was already settled
	 * @throws org.springframework.orm.ObjectOptimisticLockingFailureException on a concurrent modification
	 */
	@Transactional
	public boolean applyResult(Long transactionId, ChargeResult result) {
		Transaction transaction = transactions.findById(transactionId).orElseThrow(TransactionNotFoundException::new);
		if (transaction.getStatus() != TransactionStatus.PENDING) {
			return false;
		}
		TransactionStatus status = switch (result.outcome()) {
			case APPROVED -> TransactionStatus.APPROVED;
			case DECLINED -> TransactionStatus.DECLINED;
			case FAILED -> TransactionStatus.FAILED;
		};
		transaction.applyResult(status, result.gatewayReference());
		transactions.saveAndFlush(transaction);
		// Same database transaction: the webhook job exists if and only if the final status commits.
		webhooks.enqueueFor(transaction);
		return true;
	}

	/** Sets a still-PENDING transaction to FAILED with no gateway reference (attempts exhausted). */
	@Transactional
	public boolean failIfPending(Long transactionId) {
		return applyResult(transactionId, ChargeResult.failed(null));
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
