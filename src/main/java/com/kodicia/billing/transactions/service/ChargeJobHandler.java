package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobHandler;
import com.kodicia.billing.transactions.adapter.ChargeQuery;
import com.kodicia.billing.transactions.adapter.ChargeRequest;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import java.util.Optional;
import java.util.Set;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Charges a PENDING transaction through its gateway adapter. Runs outside any database transaction (the worker
 * calls it that way) and talks to the gateway with no transaction open; each database read or write here is its
 * own short transaction.
 *
 * <p>Idempotency: the gateway always receives the transaction's public id as idempotency key. When a previous
 * attempt may have reached the gateway (earlier attempts, or recovery from a stale lock) the gateway is asked
 * for the charge status first, and a known result is applied instead of charging again.
 *
 * <p>Failure details from adapters are never propagated: they may contain gateway secrets.
 */
@Component
public class ChargeJobHandler implements OutboxJobHandler {

	public static final String TYPE = "CHARGE";

	private final TransactionRepository transactions;
	private final GatewayResolver gateways;
	private final PaymentGatewayRegistry registry;
	private final CredentialsCipher cipher;
	private final PaymentService payments;

	public ChargeJobHandler(TransactionRepository transactions, GatewayResolver gateways,
			PaymentGatewayRegistry registry, CredentialsCipher cipher, PaymentService payments) {
		this.transactions = transactions;
		this.gateways = gateways;
		this.registry = registry;
		this.cipher = cipher;
		this.payments = payments;
	}

	@Override
	public String type() {
		return TYPE;
	}

	@Override
	public JobOutcome handle(OutboxJob job) {
		Transaction transaction = transactions.findById(job.getAggregateId()).orElse(null);
		if (transaction == null) {
			return JobOutcome.skipped();
		}
		if (transaction.getStatus() != TransactionStatus.PENDING) {
			return JobOutcome.done();
		}
		TenantGateway gateway = gateways.byIds(Set.of(transaction.getTenantGatewayId()))
				.get(transaction.getTenantGatewayId());
		if (gateway == null) {
			return JobOutcome.skipped();
		}
		Optional<PaymentGatewayAdapter> found = registry.find(gateway.getGateway().getCode());
		if (found.isEmpty()) {
			// No adapter for this gateway: the transaction stays PENDING and the job is not retried forever.
			return JobOutcome.skipped();
		}
		PaymentGatewayAdapter adapter = found.get();
		if (adapter.flow() == com.kodicia.billing.transactions.adapter.GatewayFlow.LINK) {
			// Link gateways are verified by the VERIFY job, never charged by the server.
			return JobOutcome.skipped();
		}

		String credentials;
		try {
			credentials = cipher.decrypt(gateway.getCredentialsEncrypted());
		}
		catch (RuntimeException e) {
			return JobOutcome.retry("Gateway credentials unavailable");
		}
		String idempotencyKey = transaction.getPublicId().toString();

		if (job.getAttempts() > 0 || job.isDoubtful()) {
			Optional<ChargeResult> known;
			try {
				known = adapter.queryStatus(new ChargeQuery(idempotencyKey, credentials));
			}
			catch (RuntimeException e) {
				// Unknown whether the earlier attempt charged: do not risk charging again.
				return JobOutcome.retry("Gateway status lookup failed");
			}
			if (known != null && known.isPresent()) {
				return apply(transaction.getId(), known.get());
			}
		}

		ChargeResult result;
		try {
			result = adapter.charge(new ChargeRequest(transaction.getPublicId(), transaction.getExternalId(),
					transaction.getAmount(), BillingConstants.CURRENCY, transaction.getDescription(),
					transaction.getMetadata(), idempotencyKey, credentials));
		}
		catch (RuntimeException e) {
			return JobOutcome.retry("Gateway call failed");
		}
		if (result == null) {
			return JobOutcome.retry("Gateway returned no result");
		}
		return apply(transaction.getId(), result);
	}

	/** Attempts exhausted: the transaction, if still PENDING, becomes FAILED (no reason leaked). */
	@Override
	public void onExhausted(OutboxJob job) {
		try {
			payments.failIfPending(job.getAggregateId());
		}
		catch (TransactionNotFoundException e) {
			// Nothing to fail.
		}
	}

	private JobOutcome apply(Long transactionId, ChargeResult result) {
		try {
			payments.applyResult(transactionId, result);
			return JobOutcome.done();
		}
		catch (ObjectOptimisticLockingFailureException e) {
			return JobOutcome.retry("Concurrent modification");
		}
	}
}
