package com.kodicia.billing.transactions.webhook;

import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.repository.TenantSettingsRepository;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.outbox.JobOutcome;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The part of a webhook delivery that does not depend on WHAT is reported: the tenant's URL and secret, the SSRF policy with
 * the host resolved once and pinned, the signature and the headers, and the single HTTPS call. Shared by the transaction
 * webhooks ({@link WebhookJobHandler}) and the refund webhooks ({@link RefundWebhookJobHandler}) so both follow exactly the
 * same rules. Never called inside a database transaction. The URL, the secret and anything the receiver says never reach a
 * reason, a log line or an exception message.
 */
final class SignedWebhookPoster {

	private static final int MAX_ADDRESSES_TRIED = 3;

	/**
	 * What one attempt decided: the outcome for the outbox and the outcome the delivery log would record.
	 *
	 * @param logged what happened, as the closed {@link DeliveryOutcome} list (null: nothing to report)
	 * @param httpStatus the status line of the answer, only when the receiver answered
	 */
	record Attempt(JobOutcome job, DeliveryOutcome logged, Integer httpStatus) {

		static Attempt unlogged(JobOutcome job) {
			return new Attempt(job, null, null);
		}

		static Attempt of(JobOutcome job, DeliveryOutcome logged) {
			return new Attempt(job, logged, null);
		}
	}

	private final TenantSettingsRepository settings;
	private final CredentialsCipher cipher;
	private final HostResolver resolver;
	private final WebhookSender sender;
	private final WebhookProperties properties;
	private final Clock clock;

	SignedWebhookPoster(TenantSettingsRepository settings, CredentialsCipher cipher, HostResolver resolver,
			WebhookSender sender, WebhookProperties properties, Clock clock) {
		this.settings = settings;
		this.cipher = cipher;
		this.resolver = resolver;
		this.sender = sender;
		this.properties = properties;
		this.clock = clock;
	}

	/**
	 * Order of decisions: no URL / no secret / unacceptable stored URL => SKIPPED (never sent unsigned, never retried forever).
	 * Otherwise the host is resolved ONCE, every resolved address must pass the SSRF policy, and the request goes to the
	 * validated address (pinning). Outcomes: 2xx DONE; anything else RETRY with a fixed reason.
	 *
	 * @param body builds the exact bytes that are signed and sent; called only after every check before the send passed
	 * @param redelivery asked only when the request is about to be built: whether to set the unsigned {@code Kodicia-Redelivery: true} hint
	 */
	Attempt post(Long tenantId, String eventId, Supplier<byte[]> body, BooleanSupplier redelivery) {
		TenantSettings tenantSettings = settings.findByTenantId(tenantId).orElse(null);
		if (tenantSettings == null || tenantSettings.getWebhookUrl() == null) {
			return Attempt.of(JobOutcome.skipped(), DeliveryOutcome.SKIPPED_NO_URL);
		}
		if (!tenantSettings.isWebhookSecretConfigured()) {
			return Attempt.of(JobOutcome.skipped(), DeliveryOutcome.SKIPPED_NO_SECRET);
		}
		WebhookTarget target;
		try {
			target = WebhookTarget.parse(tenantSettings.getWebhookUrl());
		}
		catch (InvalidWebhookUrlException e) {
			return Attempt.of(JobOutcome.skipped(), DeliveryOutcome.SKIPPED_NO_URL);
		}
		String secret;
		try {
			secret = cipher.decrypt(tenantSettings.getWebhookSecretEncrypted());
		}
		catch (RuntimeException e) {
			return Attempt.of(JobOutcome.retry("SECRET_UNAVAILABLE"), DeliveryOutcome.SECRET_UNAVAILABLE);
		}

		List<InetAddress> addresses;
		try {
			addresses = resolver.resolve(target.host());
		}
		catch (UnknownHostException | RuntimeException e) {
			return Attempt.of(JobOutcome.retry("CONNECTION_ERROR"), DeliveryOutcome.CONNECTION_ERROR);
		}
		if (addresses == null || addresses.isEmpty()) {
			return Attempt.of(JobOutcome.retry("CONNECTION_ERROR"), DeliveryOutcome.CONNECTION_ERROR);
		}
		if (!properties.allowPrivateAddresses() && AddressPolicy.anyBlocked(addresses)) {
			return Attempt.of(JobOutcome.retry("BLOCKED_ADDRESS"), DeliveryOutcome.BLOCKED_ADDRESS);
		}

		byte[] bytes = body.get();
		long timestamp = clock.instant().getEpochSecond();
		Map<String, String> headers = new LinkedHashMap<>();
		headers.put("Content-Type", "application/json");
		headers.put("User-Agent", WebhookJobHandler.USER_AGENT);
		headers.put("Kodicia-Event-Id", eventId);
		if (redelivery.getAsBoolean()) {
			// Not signed (the signature covers the body): a hint that the receiver may already have seen this event.
			headers.put(WebhookJobHandler.REDELIVERY_HEADER, "true");
		}
		headers.put("Kodicia-Signature", WebhookSigner.header(secret, timestamp, bytes));

		WebhookSendResult result = WebhookSendResult.connectionError();
		for (int i = 0; i < Math.min(addresses.size(), MAX_ADDRESSES_TRIED); i++) {
			result = send(new WebhookRequest(target, addresses.get(i), headers, bytes));
			if (result.kind() != WebhookSendResult.Kind.CONNECTION_ERROR) {
				break;
			}
		}
		return attempt(result);
	}

	private WebhookSendResult send(WebhookRequest request) {
		try {
			WebhookSendResult result = sender.send(request);
			return result == null ? WebhookSendResult.connectionError() : result;
		}
		catch (RuntimeException e) {
			// Only a fixed reason is kept: the message may hold the URL or the secret.
			return WebhookSendResult.connectionError();
		}
	}

	private static Attempt attempt(WebhookSendResult result) {
		return switch (result.kind()) {
			case TIMEOUT -> Attempt.of(JobOutcome.retry("TIMEOUT"), DeliveryOutcome.TIMEOUT);
			case CONNECTION_ERROR -> Attempt.of(JobOutcome.retry("CONNECTION_ERROR"), DeliveryOutcome.CONNECTION_ERROR);
			case RESPONSE -> result.status() >= 200 && result.status() <= 299
					? new Attempt(JobOutcome.done(), DeliveryOutcome.OK, result.status())
					: new Attempt(JobOutcome.retry("HTTP_" + result.status()), DeliveryOutcome.HTTP_ERROR, result.status());
		};
	}

	/** The bounded metric label of an outcome (never the reason text of a tenant-facing failure). */
	static String metricResult(JobOutcome outcome) {
		if (outcome.kind() == JobOutcome.Kind.DONE) {
			return "ok";
		}
		String reason = outcome.reason();
		if (outcome.kind() == JobOutcome.Kind.SKIPPED || reason == null) {
			return "skipped";
		}
		return switch (reason) {
			case "TIMEOUT" -> "timeout";
			case "BLOCKED_ADDRESS" -> "blocked_address";
			case "CONNECTION_ERROR", "SECRET_UNAVAILABLE" -> "connection_error";
			default -> "http_error";
		};
	}
}
