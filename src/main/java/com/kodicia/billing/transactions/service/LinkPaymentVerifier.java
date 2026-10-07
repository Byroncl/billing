package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.transactions.adapter.ChargeQuery;
import com.kodicia.billing.transactions.adapter.ChargeResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.PaymentGatewayRegistry;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionNotFoundException;
import java.util.Optional;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Asks a LINK gateway what happened to a transaction and applies a conclusive answer. Used by the VERIFY job and by the
 * on-demand check of the result endpoint. Confirm-then-trust: the status comes only from OUR server-to-server query with
 * the tenant's credentials. A call error is never a result: it only reports {@link Result#UNAVAILABLE}, and the
 * reasons are fixed texts (adapter messages may carry secrets and are dropped).
 *
 * <p>Runs outside any database transaction; the gateway is called with none open and the result is applied by the
 * guarded {@link PaymentService#applyResult} (only where the transition table allows it, event and webhook written in the same short transaction).
 */
@Component
public class LinkPaymentVerifier {

	/** What a check concluded; {@link #reason()} is safe to store in {@code last_error}. */
	public enum Result {
		SETTLED("Payment settled"), WAITING("Waiting for payment"), NO_CREDENTIALS("Gateway credentials unavailable"),
		UNAVAILABLE("Gateway status lookup failed"), CONFLICT("Concurrent modification");

		private final String reason;

		Result(String reason) {
			this.reason = reason;
		}

		public String reason() {
			return reason;
		}
	}

	private final PaymentGatewayRegistry registry;
	private final CredentialsCipher cipher;
	private final PaymentService payments;

	public LinkPaymentVerifier(PaymentGatewayRegistry registry, CredentialsCipher cipher, PaymentService payments) {
		this.registry = registry;
		this.cipher = cipher;
		this.payments = payments;
	}

	/**
	 * Checks the transaction with the provider and applies a conclusive answer with the given {@code source}: WORKER for the
	 * VERIFY job, PROVIDER_QUERY for the on-demand check of the result endpoint.
	 */
	public Result check(Transaction transaction, TenantGateway gateway, Source source) {
		Optional<PaymentGatewayAdapter> adapter = registry.find(gateway.getGateway().getCode());
		if (adapter.isEmpty() || transaction.getGatewayClientRef() == null) {
			return Result.NO_CREDENTIALS;
		}
		String credentials;
		try {
			credentials = cipher.decrypt(gateway.getCredentialsEncrypted());
		}
		catch (RuntimeException e) {
			return Result.NO_CREDENTIALS;
		}
		Optional<ChargeResult> known;
		try {
			known = adapter.get().queryStatus(new ChargeQuery(transaction.getGatewayClientRef(), credentials));
		}
		catch (RuntimeException e) {
			return Result.UNAVAILABLE;
		}
		if (known == null || known.isEmpty()) {
			return Result.WAITING;
		}
		try {
			payments.applyResult(transaction.getId(), known.get(), source);
			return Result.SETTLED;
		}
		catch (ObjectOptimisticLockingFailureException e) {
			return Result.CONFLICT;
		}
		catch (TransactionNotFoundException e) {
			return Result.SETTLED;
		}
	}
}
