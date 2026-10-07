package com.kodicia.billing.transactions.service;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.transactions.adapter.InitiationRequest;
import com.kodicia.billing.transactions.adapter.InitiationResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.domain.PaymentLinkUnavailableException;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.dto.PaymentAction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Creates the payment link of a just-committed link transaction. Runs AFTER the pay's database transaction committed and
 * outside any transaction (the gateway call can take seconds); the credentials are decrypted only here, for this call.
 * On any failure the transaction is failed (webhook queued, VERIFY job withdrawn) and the caller gets a fixed 502: no
 * provider detail is kept or shown, since it could carry secrets.
 */
@Component
public class LinkInitiator {

	private static final Logger log = LoggerFactory.getLogger(LinkInitiator.class);

	private final CredentialsCipher cipher;
	private final PaymentService payments;

	public LinkInitiator(CredentialsCipher cipher, PaymentService payments) {
		this.cipher = cipher;
		this.payments = payments;
	}

	/** @throws PaymentLinkUnavailableException when the link could not be created (the transaction is FAILED) */
	public PaymentAction initiate(Transaction transaction, TenantGateway gateway, PaymentGatewayAdapter adapter) {
		InitiationResult result;
		try {
			String credentials = cipher.decrypt(gateway.getCredentialsEncrypted());
			result = adapter.initiate(new InitiationRequest(transaction.getPublicId(), transaction.getGatewayClientRef(),
					transaction.getAmount(), BillingConstants.CURRENCY, transaction.getDescription(), credentials));
			if (result == null || result.url() == null || result.expiresAt() == null) {
				throw new IllegalStateException("The adapter returned no payment link");
			}
		}
		catch (RuntimeException e) {
			log.warn("Payment link creation failed for transaction {} ({})", transaction.getPublicId(),
					e.getClass().getSimpleName());
			payments.failInitiation(transaction.getId());
			throw new PaymentLinkUnavailableException();
		}
		payments.recordLink(transaction.getId(), result.url(), result.expiresAt());
		return PaymentAction.openUrl(result.url(), result.expiresAt());
	}
}
