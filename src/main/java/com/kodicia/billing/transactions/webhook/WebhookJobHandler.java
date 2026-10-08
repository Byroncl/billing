package com.kodicia.billing.transactions.webhook;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.repository.TenantSettingsRepository;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.observability.KodiciaMetrics;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.outbox.OutboxJobHandler;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.repository.TransactionRepository;
import com.kodicia.billing.transactions.service.GatewayResolver;
import java.math.RoundingMode;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Delivers the signed webhook of a transaction that reached a final status. Runs outside any database
 * transaction (the worker calls it that way); every repository read is its own short transaction and the HTTP
 * port is never called inside one.
 *
 * <p>Order of decisions: no transaction / not final / no URL / no secret / unacceptable stored URL => SKIPPED
 * (never sent unsigned, never retried forever). Otherwise the host is resolved ONCE, every resolved address must
 * pass the SSRF policy, and the request goes to the validated address (pinning). Outcomes: 2xx DONE; anything
 * else RETRY with a fixed reason ({@code HTTP_503}, {@code TIMEOUT}, {@code CONNECTION_ERROR},
 * {@code BLOCKED_ADDRESS}, {@code SECRET_UNAVAILABLE}); the outbox applies backoff and ends DEAD when the attempts
 * run out, with no effect on the transaction. The URL, the secret and anything the receiver says never reach a
 * reason, a log line or an exception message.
 */
@Component
public class WebhookJobHandler implements OutboxJobHandler {

	public static final String TYPE = "WEBHOOK";

	static final String USER_AGENT = "Kodicia-Webhooks/1";
	private static final int MAX_ADDRESSES_TRIED = 3;

	private final TransactionRepository transactions;
	private final TenantSettingsRepository settings;
	private final GatewayResolver gateways;
	private final CredentialsCipher cipher;
	private final HostResolver resolver;
	private final WebhookSender sender;
	private final WebhookProperties properties;
	private final Clock clock;
	private final JsonMapper json = JsonMapper.builder().build();

	public WebhookJobHandler(TransactionRepository transactions, TenantSettingsRepository settings,
			GatewayResolver gateways, CredentialsCipher cipher, HostResolver resolver, WebhookSender sender,
			WebhookProperties properties, Clock clock) {
		this.transactions = transactions;
		this.settings = settings;
		this.gateways = gateways;
		this.cipher = cipher;
		this.resolver = resolver;
		this.sender = sender;
		this.properties = properties;
		this.clock = clock;
	}

	@Override
	public String type() {
		return TYPE;
	}

	@Override
	public JobOutcome handle(OutboxJob job) {
		JobOutcome outcome = deliver(job);
		KodiciaMetrics.webhookDelivery(metricResult(outcome));
		return outcome;
	}

	/** The bounded metric label of an outcome (never the reason text of a tenant-facing failure). */
	private static String metricResult(JobOutcome outcome) {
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

	private JobOutcome deliver(OutboxJob job) {
		Map<String, Object> payload = job.getPayload();
		Object eventId = payload == null ? null : payload.get("eventId");
		Object eventType = payload == null ? null : payload.get("type");
		Object createdAt = payload == null ? null : payload.get("createdAt");
		if (!(eventId instanceof String) || !(createdAt instanceof String) || !(eventType instanceof String)
				|| !WebhookEvent.TYPES.contains(eventType)) {
			return JobOutcome.skipped();
		}
		Transaction transaction = transactions.findById(job.getAggregateId()).orElse(null);
		if (transaction == null || !transaction.getStatus().isFinal()) {
			return JobOutcome.skipped();
		}
		TenantSettings tenantSettings = settings.findByTenantId(transaction.getTenantId()).orElse(null);
		if (tenantSettings == null || tenantSettings.getWebhookUrl() == null
				|| !tenantSettings.isWebhookSecretConfigured()) {
			return JobOutcome.skipped();
		}
		WebhookTarget target;
		try {
			target = WebhookTarget.parse(tenantSettings.getWebhookUrl());
		}
		catch (InvalidWebhookUrlException e) {
			return JobOutcome.skipped();
		}
		String secret;
		try {
			secret = cipher.decrypt(tenantSettings.getWebhookSecretEncrypted());
		}
		catch (RuntimeException e) {
			return JobOutcome.retry("SECRET_UNAVAILABLE");
		}

		List<InetAddress> addresses;
		try {
			addresses = resolver.resolve(target.host());
		}
		catch (UnknownHostException | RuntimeException e) {
			return JobOutcome.retry("CONNECTION_ERROR");
		}
		if (addresses == null || addresses.isEmpty()) {
			return JobOutcome.retry("CONNECTION_ERROR");
		}
		if (!properties.allowPrivateAddresses() && AddressPolicy.anyBlocked(addresses)) {
			return JobOutcome.retry("BLOCKED_ADDRESS");
		}

		byte[] body = body((String) eventId, (String) eventType, (String) createdAt, transaction);
		long timestamp = clock.instant().getEpochSecond();
		Map<String, String> headers = new LinkedHashMap<>();
		headers.put("Content-Type", "application/json");
		headers.put("User-Agent", USER_AGENT);
		headers.put("Kodicia-Event-Id", (String) eventId);
		headers.put("Kodicia-Signature", WebhookSigner.header(secret, timestamp, body));

		WebhookSendResult result = WebhookSendResult.connectionError();
		for (int i = 0; i < Math.min(addresses.size(), MAX_ADDRESSES_TRIED); i++) {
			result = send(new WebhookRequest(target, addresses.get(i), headers, body));
			if (result.kind() != WebhookSendResult.Kind.CONNECTION_ERROR) {
				break;
			}
		}
		return outcome(result);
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

	private static JobOutcome outcome(WebhookSendResult result) {
		return switch (result.kind()) {
			case TIMEOUT -> JobOutcome.retry("TIMEOUT");
			case CONNECTION_ERROR -> JobOutcome.retry("CONNECTION_ERROR");
			case RESPONSE -> result.status() >= 200 && result.status() <= 299 ? JobOutcome.done()
					: JobOutcome.retry("HTTP_" + result.status());
		};
	}

	/** The exact bytes that are signed and sent. Public ids and business data only: no internal ids, no secrets. */
	private byte[] body(String eventId, String eventType, String createdAt, Transaction t) {
		Map<String, Object> data = new LinkedHashMap<>();
		data.put("transactionId", t.getPublicId().toString());
		data.put("externalId", t.getExternalId());
		data.put("amount", t.getAmount().setScale(2, RoundingMode.HALF_UP).toPlainString());
		data.put("currency", BillingConstants.CURRENCY);
		data.put("status", t.getStatus().name());
		data.put("gatewayCode", gatewayCode(t));
		data.put("gatewayReference", t.getGatewayReference());
		data.put("metadata", t.getMetadata() == null ? Map.of() : t.getMetadata());
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("id", eventId);
		event.put("type", eventType);
		event.put("createdAt", Instant.parse(createdAt).toString());
		event.put("data", data);
		return json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8);
	}

	private String gatewayCode(Transaction t) {
		TenantGateway gateway = gateways.byIds(Set.of(t.getTenantGatewayId())).get(t.getTenantGatewayId());
		return gateway == null ? null : gateway.getGateway().getCode();
	}

	/** Intentionally nothing: a dead webhook never changes the transaction. */
	@Override
	public void onExhausted(OutboxJob job) {
	}
}
