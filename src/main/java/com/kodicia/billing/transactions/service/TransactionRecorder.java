package com.kodicia.billing.transactions.service;

import com.kodicia.billing.transactions.domain.EventType;
import com.kodicia.billing.transactions.domain.ReasonCode;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionEvent;
import com.kodicia.billing.transactions.repository.TransactionEventRepository;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import com.kodicia.billing.transactions.webhook.WebhookEnqueuer;
import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The single choke point of the status history. Together with {@link Transaction#transitionTo} (the only place a status
 * changes) this is the ONLY code that moves a transaction between statuses, so a status can never change without its event:
 * the change, its event and, for a final status, the tenant webhook job are written in the SAME database transaction (the
 * caller's: every method requires one, {@link Propagation#MANDATORY}). A rolled-back change therefore leaves no event and no
 * webhook; a refused or idempotent no-op transition (illegal from the current status, or already applied) writes nothing.
 */
@Service
public class TransactionRecorder {

	private final TransactionRepository transactions;
	private final TransactionEventRepository events;
	private final WebhookEnqueuer webhooks;
	private final Clock clock;

	public TransactionRecorder(TransactionRepository transactions, TransactionEventRepository events,
			WebhookEnqueuer webhooks, Clock clock) {
		this.transactions = transactions;
		this.events = events;
		this.webhooks = webhooks;
		this.clock = clock;
	}

	/** Records that {@code transaction} (already saved, so it has an id) was created: the only event with no previous status. */
	@Transactional(propagation = Propagation.MANDATORY)
	public void recordCreated(Transaction transaction, Source source) {
		events.save(TransactionEvent.created(transaction.getId(), source, clock.instant()));
	}

	/**
	 * Records that the provider notified us about {@code transaction} ({@link EventType#PROVIDER_NOTIFIED}): a STATUS-NEUTRAL event
	 * whose from and to status are the transaction's current one. It is not a transition: the status, the version and the webhook
	 * are untouched, only the history row is written (in the caller's database transaction).
	 *
	 * @param providerStatus the provider's own fixed short code ("2" or "3" for Payphone), or null; anything else is dropped
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void recordNotified(Transaction transaction, Source source, String providerStatus) {
		events.save(TransactionEvent.notified(transaction.getId(), transaction.getStatus(), source, providerStatus,
				clock.instant()));
	}

	/**
	 * Records a refund event ({@link EventType#REFUND_REQUESTED}, {@link EventType#REFUND_COMPLETED} or
	 * {@link EventType#REFUND_FAILED}): STATUS-NEUTRAL like {@link #recordNotified}. The transaction, its status, its version and its
	 * webhooks are untouched; only the history row is written, in the caller's database transaction, with the status the transaction
	 * has as both its from and its to status. The refund's own webhook is the refund settlement's concern, not the recorder's.
	 *
	 * @param reason the fixed reason code of the refund (the requester's reason, the confirmation or the failure code)
	 * @throws IllegalArgumentException when {@code type} is not a refund event
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void recordRefund(Transaction transaction, EventType type, ReasonCode reason, Source source) {
		events.save(TransactionEvent.refund(transaction.getId(), transaction.getStatus(), type, reason, source,
				clock.instant()));
	}

	/**
	 * Moves the transaction to the status {@code type} leads to, when the transition table allows it, and writes the event
	 * (and the webhook job when the new status is final) in the caller's database transaction.
	 *
	 * @param providerStatus the provider's own short status code, or null (anything but a short code is dropped)
	 * @param reference the gateway reference to store, or null to keep the current one
	 * @return true when the transition was applied, false when it was refused (nothing was written)
	 * @throws org.springframework.orm.ObjectOptimisticLockingFailureException on a concurrent modification
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean transition(Transaction transaction, EventType type, ReasonCode reason, Source source,
			String providerStatus, String reference) {
		Optional<TransactionEvent> event = transaction.transitionTo(type, reason, source, providerStatus, reference,
				clock.instant());
		if (event.isEmpty()) {
			return false;
		}
		transactions.saveAndFlush(transaction);
		events.save(event.get());
		// Same database transaction: the webhook job exists if and only if the final status (and its event) commit.
		if (transaction.getStatus().isFinal()) {
			webhooks.enqueueFor(transaction);
		}
		return true;
	}
}
