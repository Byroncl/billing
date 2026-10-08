package com.kodicia.billing.transactions.service;

import com.kodicia.billing.apikeys.service.ApiKeySecrets;
import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.outbox.OutboxProperties;
import com.kodicia.billing.outbox.OutboxService;
import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.IdempotencyKeyReusedException;
import com.kodicia.billing.transactions.domain.InvalidRefundAmountException;
import com.kodicia.billing.transactions.domain.Refund;
import com.kodicia.billing.transactions.domain.RefundReason;
import com.kodicia.billing.transactions.domain.RefundRefusedException;
import com.kodicia.billing.transactions.domain.RefundRefusedException.Refusal;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.RequesterKind;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.RefundRepository;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Requests refunds (T35a). Provider-neutral: what a gateway can do comes from its REVERSAL capability, resolved through the central
 * {@link CapabilityGuard}; no provider is named here.
 *
 * <p><b>One database transaction, one lock.</b> {@link #create} runs in ONE database transaction whose first statement locks the
 * refunded transaction's row ({@link TransactionLock}: JPQL lock with the bounded timeout, so a busy transaction answers 503 and
 * writes nothing). Under that lock it validates, records the REQUESTED refund, its REFUND job and the REFUND_REQUESTED history
 * event together, so they exist if and only if the request commits. No provider is called here; the job does that later, outside any
 * transaction.
 *
 * <p><b>What is refundable, and why in-flight refunds count.</b> {@code refundable = amount - refunded_amount - (the amounts of the
 * refunds still REQUESTED or PROCESSING)}, computed under the lock. {@code refunded_amount} only holds COMPLETED refunds, so without
 * the reservation two concurrent requests could both pass the check against the same unchanged figure and promise more than the
 * payment holds. A refund that FAILS leaves the in-flight states and so gives its amount back automatically; a COMPLETED one moves
 * from the reservation to {@code refunded_amount} in the settlement's own transaction (under the same lock), so the total never
 * changes. The invariant is therefore held by the lock for the in-flight part and by a CHECK for the completed part.
 *
 * <p><b>Order of the checks</b> (the first that fails wins): amount shape 422, idempotency key shape 400 (both before any database
 * work), transaction exists for the tenant 404, replay of the same key and request (answers the stored refund whatever its state),
 * transaction APPROVED 409, gateway supports REVERSAL for this tenant 409, window open 409, amount within the refundable 409, partial
 * only when the capability declares it 409. A request whose body differs from the one stored under its key is a 422.
 */
@Service
public class RefundService {

	private final TransactionLock lock;
	private final RefundRepository refunds;
	private final TransactionEventRepository events;
	private final GatewayResolver gateways;
	private final CapabilityGuard guard;
	private final TransactionRecorder recorder;
	private final OutboxService outbox;
	private final OutboxProperties outboxProperties;
	private final Clock clock;
	private final TransactionTemplate transactionTemplate;

	public RefundService(TransactionLock lock, RefundRepository refunds, TransactionEventRepository events,
			GatewayResolver gateways, CapabilityGuard guard, TransactionRecorder recorder, OutboxService outbox,
			OutboxProperties outboxProperties, Clock clock, PlatformTransactionManager transactionManager) {
		this.lock = lock;
		this.refunds = refunds;
		this.events = events;
		this.gateways = gateways;
		this.guard = guard;
		this.recorder = recorder;
		this.outbox = outbox;
		this.outboxProperties = outboxProperties;
		this.clock = clock;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	/**
	 * What a refund request asks for. {@code amount} null means "everything that is still refundable". {@code requestedById} is the
	 * id of the API key (or platform user); {@code idempotencyKey} is the caller's header value, or null.
	 */
	public record CreateRefund(Long tenantId, UUID transactionPublicId, BigDecimal amount, RefundReason reason,
			RequesterKind requestedByKind, Long requestedById, String idempotencyKey) {

		/** A null tenant means "any tenant" and is only for staff: an API key always acts inside its own tenant. */
		public CreateRefund {
			if (tenantId == null && requestedByKind != RequesterKind.PLATFORM_USER) {
				throw new IllegalArgumentException("Only a platform user may refund across tenants");
			}
		}

		/** A staff request: any tenant's transaction, requested by the platform user with this internal id. */
		public static CreateRefund byStaff(UUID transactionPublicId, BigDecimal amount, RefundReason reason,
				Long platformUserId, String idempotencyKey) {
			return new CreateRefund(null, transactionPublicId, amount, reason, RequesterKind.PLATFORM_USER, platformUserId,
					idempotencyKey);
		}
	}

	/** The stored refund, the public id of its transaction, and whether it is the replay of an earlier request. */
	public record Created(Refund refund, UUID transactionPublicId, boolean replayed) {
	}

	/**
	 * Records a REQUESTED refund (or replays the one this requester already made with the same key and request).
	 *
	 * @throws InvalidRefundAmountException (422) when the amount is not positive or has more than 2 decimals
	 * @throws com.kodicia.billing.transactions.domain.InvalidIdempotencyKeyException (400) when the key is malformed
	 * @throws TransactionNotFoundException (404) for an unknown transaction or another tenant's
	 * @throws IdempotencyKeyReusedException (422) when the key was used with another request
	 * @throws RefundRefusedException (409) when the state of the payment or of the gateway does not allow it
	 * @throws org.springframework.dao.PessimisticLockingFailureException (503) when the transaction lock times out
	 */
	public Created create(CreateRefund command) {
		return create(command, created -> {
		});
	}

	/**
	 * The same, and {@code inTransaction} runs INSIDE the creating database transaction, once, only for a refund this call really
	 * recorded (never for a replay), after the refund, its job and its history event were written: whatever it writes (the staff
	 * audit row) commits or rolls back together with the refund. If it throws, nothing of the request is kept.
	 */
	public Created create(CreateRefund command, Consumer<Created> inTransaction) {
		BigDecimal amount = validatedAmount(command.amount());
		String key = command.idempotencyKey() == null ? null : IdempotencyKeys.validate(command.idempotencyKey());
		String hash = key == null ? null : requestHash(command, amount);
		try {
			return transactionTemplate.execute(status -> createLocked(command, amount, key, hash, inTransaction));
		}
		catch (DataIntegrityViolationException e) {
			if (key == null) {
				throw e;
			}
			// The same key raced on ANOTHER transaction (different row locks) and lost the unique index: the winner is committed now,
			// so one retry finds it and answers as any later request would (a replay, or the "key reused" refusal).
			return transactionTemplate.execute(status -> createLocked(command, amount, key, hash, inTransaction));
		}
	}

	/**
	 * What can still be refunded of the transaction: its amount minus the COMPLETED refunds minus the refunds in flight. Only a
	 * stable figure when read under the transaction's lock (as {@link #create} does); elsewhere it is a snapshot for display.
	 */
	@Transactional(readOnly = true)
	public BigDecimal refundableAmount(Transaction transaction) {
		BigDecimal inFlight = refunds.sumByTransactionAndStatus(transaction.getId(), RefundStatus.IN_FLIGHT);
		BigDecimal left = transaction.getAmount().subtract(transaction.getRefundedAmount()).subtract(inFlight);
		return left.signum() < 0 ? BigDecimal.ZERO.setScale(2) : left.setScale(2);
	}

	private Created createLocked(CreateRefund command, BigDecimal explicitAmount, String key, String hash,
			Consumer<Created> inTransaction) {
		// The lock is the FIRST statement: everything below sees what every earlier request and settlement committed.
		Transaction transaction = (command.tenantId() == null ? lock.acquireOfAnyTenant(command.transactionPublicId())
				: lock.acquire(command.transactionPublicId(), command.tenantId()))
				.orElseThrow(TransactionNotFoundException::new);

		if (key != null) {
			Optional<Refund> existing = refunds.findByRequestedByKindAndRequestedByIdAndIdempotencyKey(
					command.requestedByKind(), command.requestedById(), key);
			if (existing.isPresent()) {
				if (!hash.equals(existing.get().getRequestHash())) {
					throw new IdempotencyKeyReusedException();
				}
				return new Created(existing.get(), transaction.getPublicId(), true);
			}
		}

		if (transaction.getStatus() != TransactionStatus.APPROVED) {
			throw new RefundRefusedException(Refusal.TRANSACTION_NOT_APPROVED);
		}
		GatewayCapabilities capabilities = reversalCapabilities(transaction)
				.orElseThrow(() -> new RefundRefusedException(Refusal.CAPABILITY_UNAVAILABLE));

		Instant now = clock.instant();
		Optional<Instant> deadline = RefundWindow.deadline(capabilities, approvedAt(transaction));
		if (deadline.isPresent() && !now.isBefore(deadline.get())) {
			throw new RefundRefusedException(Refusal.WINDOW_CLOSED);
		}

		BigDecimal refundable = refundableAmount(transaction);
		BigDecimal amount = explicitAmount != null ? explicitAmount : refundable;
		if (amount.signum() <= 0 || amount.compareTo(refundable) > 0) {
			throw new RefundRefusedException(Refusal.AMOUNT_EXCEEDS_REFUNDABLE);
		}
		boolean partial = amount.compareTo(transaction.getAmount()) != 0;
		if (partial && !Boolean.TRUE.equals(capabilities.parameters(Capability.REVERSAL).get("partial"))) {
			throw new RefundRefusedException(Refusal.PARTIAL_NOT_SUPPORTED);
		}

		Refund refund = refunds.saveAndFlush(Refund.request(transaction.getTenantId(), transaction.getId(), amount,
				command.reason(), command.requestedByKind(), command.requestedById(), key, hash, now));
		recorder.recordRefund(transaction, EventType.REFUND_REQUESTED, command.reason().eventReason(), Source.API);
		// Same database transaction: the job exists if and only if the REQUESTED refund does. A job of a same-day provider ends at
		// the cutoff of its window (it retries until then, then fails the refund WINDOW_CLOSED); any other is bounded by attempts.
		if (deadline.isPresent()) {
			outbox.enqueue(RefundJobHandler.TYPE, refund.getId(), null, 1, Duration.ZERO, deadline.get());
		}
		else {
			outbox.enqueue(RefundJobHandler.TYPE, refund.getId(), null, outboxProperties.maxAttempts());
		}
		Created created = new Created(refund, transaction.getPublicId(), false);
		inTransaction.accept(created);
		return created;
	}

	/**
	 * The tenant's EFFECTIVE capability document of the transaction's gateway when it includes REVERSAL; empty when the gateway
	 * is gone, has no adapter, does not declare a reversal or the tenant switched it off.
	 */
	private Optional<GatewayCapabilities> reversalCapabilities(Transaction transaction) {
		TenantGateway gateway = gateways.byIds(Set.of(transaction.getTenantGatewayId())).get(transaction.getTenantGatewayId());
		if (gateway == null) {
			return Optional.empty();
		}
		return guard.effective(gateway).filter(document -> document.supports(Capability.REVERSAL));
	}

	/**
	 * When the payment was approved: the instant of its APPROVED history event (the provider's own "day of the transaction" is the
	 * day it was paid, which for a payment link can be later than its creation); the creation instant for a transaction that has no
	 * such event.
	 */
	private Instant approvedAt(Transaction transaction) {
		return events.findFirstByTransactionIdAndEventTypeOrderByOccurredAtAscIdAsc(transaction.getId(), EventType.APPROVED)
				.map(TransactionEvent::getOccurredAt).orElse(transaction.getCreatedAt());
	}

	/** Positive with at most 2 decimals, stored at scale 2; null stays null (everything that is left). */
	private static BigDecimal validatedAmount(BigDecimal amount) {
		if (amount == null) {
			return null;
		}
		if (amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2) {
			throw new InvalidRefundAmountException();
		}
		return amount.setScale(2, java.math.RoundingMode.UNNECESSARY);
	}

	/**
	 * SHA-256 of a canonical form of the request: the transaction, the amount at scale 2 (or "everything left") and the reason, so
	 * {@code 10} equals {@code 10.00} and any other difference is a different request.
	 */
	private static String requestHash(CreateRefund command, BigDecimal amount) {
		return ApiKeySecrets.hash("refund-v1|" + command.transactionPublicId() + "|"
				+ (amount == null ? "full" : amount.toPlainString()) + "|" + command.reason());
	}
}
