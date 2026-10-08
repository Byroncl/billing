package com.kodicia.billing.transactions.service;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.transactions.adapter.InitiationRequest;
import com.kodicia.billing.transactions.adapter.InitiationResult;
import com.kodicia.billing.transactions.adapter.PaymentGatewayAdapter;
import com.kodicia.billing.transactions.adapter.ProviderRateLimitedException;
import com.kodicia.billing.transactions.domain.PaymentLinkUnavailableException;
import com.kodicia.billing.transactions.domain.Source;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.dto.PaymentAction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Creates the payment link of a link transaction: of a just-committed one right after the pay's database transaction (the
 * synchronous path), or of a QUEUED one at its slot (the INITIATE_LINK job). Runs outside any transaction (the gateway call can
 * take seconds); the credentials are decrypted only here, for this call.
 * On any failure the transaction is failed (webhook queued, VERIFY job withdrawn) and the caller gets a fixed 502: no
 * provider detail is kept or shown, since it could carry secrets.
 */
@Component
public class LinkInitiator {

	private static final Logger log = LoggerFactory.getLogger(LinkInitiator.class);

	private final CredentialsCipher cipher;
	private final PaymentService payments;
	private final ProviderRateLimitLog rateLimitLog;

	public LinkInitiator(CredentialsCipher cipher, PaymentService payments, ProviderRateLimitLog rateLimitLog) {
		this.cipher = cipher;
		this.payments = payments;
		this.rateLimitLog = rateLimitLog;
	}

	/**
	 * The synchronous path (source WIDGET): the pay request creates the link right after its transaction committed.
	 *
	 * @throws PaymentLinkUnavailableException when the link could not be created (the transaction is FAILED)
	 */
	public PaymentAction initiate(Transaction transaction, TenantGateway gateway, PaymentGatewayAdapter adapter) {
		return initiate(transaction, gateway, adapter, Source.WIDGET);
	}

	/**
	 * Creates the link and records the outcome with the given source: WIDGET for the pay request itself, WORKER for the
	 * INITIATE_LINK job of a QUEUED transaction. ONE failure handling for both paths (FAILED, LINK_FAILED, reason
	 * LINK_CREATION_FAILED, the transaction.failed webhook once, the VERIFY job withdrawn). The ONE exception is a provider
	 * rate-limit answer ({@code adapter.isRateLimited}): it is transient and fails nothing, the transaction is left as it is and
	 * {@link ProviderRateLimitedException} tells the caller to queue it and back off.
	 *
	 * @throws PaymentLinkUnavailableException when the link could not be created (the transaction is FAILED)
	 * @throws ProviderRateLimitedException when the provider rate limited the request (nothing was changed)
	 */
	public PaymentAction initiate(Transaction transaction, TenantGateway gateway, PaymentGatewayAdapter adapter,
			Source source) {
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
			if (adapter.isRateLimited(e)) {
				// The provider says "too many requests": transient, never a failure of the payment. The transaction is left as it is
				// (the caller queues it and backs off); one WARN line per window, with nothing the provider answered.
				rateLimitLog.report(transaction.getTenantGatewayId(), "link creation");
				throw new ProviderRateLimitedException();
			}
			log.warn("Payment link creation failed for transaction {} ({})", transaction.getPublicId(),
					e.getClass().getSimpleName());
			payments.failInitiation(transaction.getId(), source);
			throw new PaymentLinkUnavailableException();
		}
		payments.recordLink(transaction.getId(), result.url(), result.expiresAt(), source);
		return PaymentAction.openUrl(result.url(), result.expiresAt());
	}
}
