package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.outbox.JobOutcome;
import com.kodicia.billing.outbox.MutableClock;
import com.kodicia.billing.outbox.OutboxJob;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeHostResolver;
import com.kodicia.billing.transactions.FakeWebhookInfra.FakeWebhookSender;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.GatewayResolver;
import com.kodicia.billing.transactions.webhook.WebhookJobHandler;
import com.kodicia.billing.transactions.webhook.WebhookProperties;
import com.kodicia.billing.transactions.webhook.WebhookRequest;
import com.kodicia.billing.transactions.webhook.WebhookSendResult;
import com.kodicia.billing.transactions.webhook.WebhookSigner;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The WEBHOOK job handler with fake DNS and a fake HTTPS port: body, signature, outcomes and the SSRF guard. */
class WebhookJobHandlerTest extends TransactionsTestSupport {

	static final String SECRET = "whsec_unit_test_secret_value";
	static final String URL = "https://hooks.example.com/in/very-private-token?k=also-private";

	@Autowired
	FakeHostResolver resolver;
	@Autowired
	FakeWebhookSender sender;
	@Autowired
	GatewayResolver gatewayResolver;
	@Autowired
	WebhookJobHandler beanHandler;

	private final MutableClock clock = new MutableClock(Instant.parse("2026-03-04T05:06:07Z"));
	private final JsonMapper json = JsonMapper.builder().build();
	private WebhookJobHandler handler;

	@BeforeEach
	void setUp() {
		resolver.reset();
		sender.reset();
		handler = handler(WebhookProperties.defaults());
	}

	private WebhookJobHandler handler(WebhookProperties props) {
		return new WebhookJobHandler(transactions, settingsRepository, gatewayResolver, cipher, resolver, sender,
				props, clock);
	}

	private Merchant configured(String url, String secret) {
		Merchant m = merchantWithAdapter();
		webhookSettings(m, url, secret);
		return m;
	}

	private Transaction finalTransaction(Merchant m, TransactionStatus status) {
		return seedTransaction(m, "order-77", "10.50", status, Instant.now());
	}

	private OutboxJob job(Transaction t) {
		return job(t, UUID.randomUUID().toString());
	}

	private OutboxJob job(Transaction t, String eventId) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("eventId", eventId);
		payload.put("type", "transaction." + t.getStatus().name().toLowerCase());
		payload.put("createdAt", "2026-03-04T05:00:00Z");
		return OutboxJob.create("WEBHOOK", t.getId(), payload, 8, clock.instant());
	}

	private static String hmacHex(String secret, String data) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		return java.util.HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
	}

	@Test
	void typeIsWebhookAndTheBeanIsRegistered() {
		assertThat(handler.type()).isEqualTo("WEBHOOK");
		assertThat(beanHandler.type()).isEqualTo("WEBHOOK");
	}

	@Test
	void noWebhookUrlIsSkippedAndNothingIsSent() {
		Merchant m = configured(null, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		assertThat(handler.handle(job(t)).kind()).isEqualTo(JobOutcome.Kind.SKIPPED);
		assertThat(sender.requests).isEmpty();
		assertThat(resolver.calls).isEmpty();
	}

	@Test
	void noSecretIsSkippedNeverSentUnsigned() {
		Merchant m = configured(URL, null);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		assertThat(handler.handle(job(t)).kind()).isEqualTo(JobOutcome.Kind.SKIPPED);
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void noSettingsRowAtAllIsSkipped() {
		Transaction t = finalTransaction(merchantWithAdapter(), TransactionStatus.APPROVED);
		assertThat(handler.handle(job(t)).kind()).isEqualTo(JobOutcome.Kind.SKIPPED);
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void missingTransactionIsSkipped() {
		OutboxJob job = OutboxJob.create("WEBHOOK", 987654321L, Map.of("eventId", UUID.randomUUID().toString(),
				"type", "transaction.approved", "createdAt", "2026-03-04T05:00:00Z"), 8, clock.instant());
		assertThat(handler.handle(job).kind()).isEqualTo(JobOutcome.Kind.SKIPPED);
	}

	@Test
	void aStillPendingTransactionIsSkippedBecausePendingEmitsNothing() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.PENDING);
		OutboxJob job = OutboxJob.create("WEBHOOK", t.getId(), Map.of("eventId", UUID.randomUUID().toString(), "type",
				"transaction.approved", "createdAt", "2026-03-04T05:00:00Z"), 8, clock.instant());
		assertThat(handler.handle(job).kind()).isEqualTo(JobOutcome.Kind.SKIPPED);
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void aStoredUrlThatIsNotAcceptableIsSkippedWithoutResolvingOrSending() {
		Merchant m = configured(URL, SECRET);
		for (String bad : List.of("http://hooks.example.com/x", "https://u:p@hooks.example.com/x", "ftp://x/y")) {
			var stored = settingsRepository.findByTenantId(m.tenant().getId()).orElseThrow();
			stored.replace(bad, null);
			settingsRepository.saveAndFlush(stored);
			Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
			assertThat(handler.handle(job(t)).kind()).as(bad).isEqualTo(JobOutcome.Kind.SKIPPED);
		}
		assertThat(sender.requests).isEmpty();
		assertThat(resolver.calls).isEmpty();
	}

	@Test
	void twoHundredIsDoneAndTheRequestIsHeldToTheContract() throws Exception {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		String eventId = UUID.randomUUID().toString();

		JobOutcome outcome = handler.handle(job(t, eventId));

		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(sender.requests).hasSize(1);
		WebhookRequest request = sender.requests.get(0);
		assertThat(request.target().host()).isEqualTo("hooks.example.com");
		assertThat(request.target().pathAndQuery()).isEqualTo("/in/very-private-token?k=also-private");
		assertThat(request.address()).isEqualTo(FakeHostResolver.PUBLIC);
		Map<String, String> h = request.headers();
		assertThat(h).containsEntry("Content-Type", "application/json").containsEntry("User-Agent", "Kodicia-Webhooks/1")
				.containsEntry("Kodicia-Event-Id", eventId);
		long t0 = clock.instant().getEpochSecond();
		String expected = "t=" + t0 + ",v1=" + hmacHex(SECRET, t0 + "." + new String(request.body(), StandardCharsets.UTF_8));
		assertThat(h.get("Kodicia-Signature")).as("independent HMAC over t.rawBody").isEqualTo(expected);
		assertThat(WebhookSigner.verify(SECRET, h.get("Kodicia-Signature"), request.body())).isTrue();
	}

	@Test
	void theBodyHasTheDocumentedShapeAndNoInternalIds() throws Exception {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		String eventId = UUID.randomUUID().toString();
		handler.handle(job(t, eventId));

		byte[] raw = sender.requests.get(0).body();
		JsonNode body = json.readTree(raw);
		Set<String> top = new HashSet<>();
		body.propertyNames().forEach(top::add);
		assertThat(top).containsExactlyInAnyOrder("id", "type", "createdAt", "data");
		assertThat(body.get("id").asString()).isEqualTo(eventId);
		assertThat(body.get("type").asString()).isEqualTo("transaction.approved");
		assertThat(Instant.parse(body.get("createdAt").asString())).isEqualTo(Instant.parse("2026-03-04T05:00:00Z"));
		JsonNode data = body.get("data");
		Set<String> dataKeys = new HashSet<>();
		data.propertyNames().forEach(dataKeys::add);
		assertThat(dataKeys).containsExactlyInAnyOrder("transactionId", "externalId", "amount", "currency", "status",
				"gatewayCode", "gatewayReference", "metadata");
		assertThat(data.get("transactionId").asString()).isEqualTo(t.getPublicId().toString());
		assertThat(data.get("externalId").asString()).isEqualTo("order-77");
		assertThat(data.get("amount").isString()).as("amount is a string").isTrue();
		assertThat(data.get("amount").asString()).isEqualTo("10.50");
		assertThat(data.get("currency").asString()).isEqualTo("USD");
		assertThat(data.get("status").asString()).isEqualTo("APPROVED");
		assertThat(data.get("gatewayCode").asString()).isEqualTo(FakeGatewayAdapter.CODE);
		assertThat(data.get("gatewayReference").asString()).isEqualTo("ref-APPROVED");
		assertThat(data.get("metadata").get("k").asString()).isEqualTo("v");

		String text = new String(raw, StandardCharsets.UTF_8);
		assertThat(text).doesNotContain("tenantId").doesNotContain("tenantGatewayId").doesNotContain("checkoutSession")
				.doesNotContain("credentials").doesNotContain(SECRET).doesNotContain("gw-secret");
		assertThat(text).doesNotContain("\"id\":" + t.getId() + ",").doesNotContain("\"id\":" + t.getId() + "}");
	}

	@Test
	void eventTypeFollowsTheFinalStatus() throws Exception {
		Merchant m = configured(URL, SECRET);
		for (TransactionStatus status : List.of(TransactionStatus.DECLINED, TransactionStatus.FAILED)) {
			Transaction t = finalTransaction(m, status);
			handler.handle(job(t));
			JsonNode body = json.readTree(sender.requests.get(sender.requests.size() - 1).body());
			assertThat(body.get("type").asString()).isEqualTo("transaction." + status.name().toLowerCase());
			assertThat(body.get("data").get("status").asString()).isEqualTo(status.name());
		}
	}

	@Test
	void nullMetadataAndReferenceStillProduceValidJson() throws Exception {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.FAILED);
		org.springframework.test.util.ReflectionTestUtils.setField(t, "gatewayReference", null);
		transactions.saveAndFlush(t);
		handler.handle(job(t));
		JsonNode data = json.readTree(sender.requests.get(0).body()).get("data");
		assertThat(data.get("gatewayReference").isNull()).isTrue();
		assertThat(data.get("metadata").isObject()).isTrue();
	}

	@Test
	void eventIdIsStableAcrossRetriesWhileTheTimestampChanges() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		OutboxJob job = job(t);
		sender.behaviour = r -> WebhookSendResult.response(503);

		handler.handle(job);
		clock.advance(Duration.ofMinutes(5));
		handler.handle(job);

		WebhookRequest first = sender.requests.get(0);
		WebhookRequest second = sender.requests.get(1);
		assertThat(second.headers().get("Kodicia-Event-Id")).isEqualTo(first.headers().get("Kodicia-Event-Id"));
		assertThat(second.headers().get("Kodicia-Signature")).isNotEqualTo(first.headers().get("Kodicia-Signature"));
		assertThat(second.headers().get("Kodicia-Signature")).startsWith("t=" + clock.instant().getEpochSecond());
		assertThat(second.body()).as("the body is identical across attempts").isEqualTo(first.body());
	}

	@Test
	void nonTwoHundredStatusesRetryWithAFixedReason() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		for (int status : new int[] { 100, 199, 300, 301, 302, 307, 400, 401, 404, 410, 429, 500, 502, 503 }) {
			sender.behaviour = r -> WebhookSendResult.response(status);
			JobOutcome outcome = handler.handle(job(t));
			assertThat(outcome.kind()).as("status " + status).isEqualTo(JobOutcome.Kind.RETRY);
			assertThat(outcome.reason()).isEqualTo("HTTP_" + status);
		}
		for (int status : new int[] { 200, 201, 202, 204, 299 }) {
			sender.behaviour = r -> WebhookSendResult.response(status);
			assertThat(handler.handle(job(t)).kind()).as("status " + status).isEqualTo(JobOutcome.Kind.DONE);
		}
	}

	@Test
	void timeoutAndConnectionErrorsRetryWithFixedReasons() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		sender.behaviour = r -> WebhookSendResult.timeout();
		assertThat(handler.handle(job(t))).isEqualTo(JobOutcome.retry("TIMEOUT"));
		sender.behaviour = r -> WebhookSendResult.connectionError();
		assertThat(handler.handle(job(t))).isEqualTo(JobOutcome.retry("CONNECTION_ERROR"));
	}

	@Test
	void anUnexpectedSenderExceptionBecomesAFixedReasonWithoutItsMessage() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		sender.behaviour = r -> {
			throw new IllegalStateException("boom " + SECRET + " " + URL);
		};
		JobOutcome outcome = handler.handle(job(t));
		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.RETRY);
		assertThat(outcome.reason()).isEqualTo("CONNECTION_ERROR");
	}

	@Test
	void anUnresolvableHostRetriesAsConnectionError() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		resolver.behaviour = host -> null;
		assertThat(handler.handle(job(t))).isEqualTo(JobOutcome.retry("CONNECTION_ERROR"));
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void everyBlockedAddressClassIsRefusedAndNothingIsSent() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		for (String literal : List.of("127.0.0.1", "::1", "10.1.2.3", "172.16.5.5", "172.31.0.1", "192.168.1.1",
				"169.254.169.254", "169.254.1.1", "fe80::1", "fc00::1", "fd00::5", "0.0.0.0", "::", "224.0.0.1",
				"ff02::1", "::ffff:127.0.0.1", "::ffff:10.0.0.1", "::ffff:169.254.169.254", "100.64.0.1")) {
			resolver.behaviour = host -> List.of(FakeWebhookInfra.ip(literal));
			assertThat(handler.handle(job(t))).as(literal).isEqualTo(JobOutcome.retry("BLOCKED_ADDRESS"));
		}
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void mixedAnswersAreRefusedWhenAnyAddressIsBlocked() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		resolver.behaviour = host -> List.of(FakeHostResolver.PUBLIC, FakeWebhookInfra.ip("10.0.0.7"));
		assertThat(handler.handle(job(t))).isEqualTo(JobOutcome.retry("BLOCKED_ADDRESS"));
		resolver.behaviour = host -> List.of(FakeWebhookInfra.ip("10.0.0.7"), FakeHostResolver.PUBLIC);
		assertThat(handler.handle(job(t))).isEqualTo(JobOutcome.retry("BLOCKED_ADDRESS"));
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void ipLiteralUrlsAreValidatedLikeResolvedHosts() {
		Merchant m = configured("https://169.254.169.254/latest/meta-data", SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		resolver.behaviour = host -> List.of(FakeWebhookInfra.ip(host));
		assertThat(handler.handle(job(t))).isEqualTo(JobOutcome.retry("BLOCKED_ADDRESS"));
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void theValidatedAddressIsTheOneConnectedToAndDnsIsResolvedExactlyOnce() throws UnknownHostException {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		InetAddress first = FakeHostResolver.PUBLIC;
		// DNS rebinding: the first answer is public, any later answer points inside the network.
		int[] lookups = { 0 };
		resolver.behaviour = host -> lookups[0]++ == 0 ? List.of(first) : List.of(FakeWebhookInfra.ip("169.254.169.254"));

		JobOutcome outcome = handler.handle(job(t));

		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(resolver.calls).as("resolved once per attempt").hasSize(1);
		assertThat(sender.requests).hasSize(1);
		assertThat(sender.requests.get(0).address()).isEqualTo(first);
		assertThat(sender.requests.get(0).target().host()).as("original host kept for Host/SNI")
				.isEqualTo("hooks.example.com");
	}

	@Test
	void everyAttemptReResolvesAndRevalidates() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		OutboxJob job = job(t);
		sender.behaviour = r -> WebhookSendResult.response(500);
		assertThat(handler.handle(job).kind()).isEqualTo(JobOutcome.Kind.RETRY);
		resolver.behaviour = host -> List.of(FakeWebhookInfra.ip("192.168.0.9"));
		assertThat(handler.handle(job)).isEqualTo(JobOutcome.retry("BLOCKED_ADDRESS"));
		assertThat(sender.requests).hasSize(1);
	}

	@Test
	void connectionErrorsFallBackToTheNextValidatedAddressOnly() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		InetAddress a = FakeHostResolver.PUBLIC;
		InetAddress b = FakeWebhookInfra.ip("2606:4700:4700::1111");
		resolver.behaviour = host -> List.of(a, b);
		sender.behaviour = r -> r.address().equals(a) ? WebhookSendResult.connectionError()
				: WebhookSendResult.response(200);

		assertThat(handler.handle(job(t)).kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(sender.requests.stream().map(WebhookRequest::address)).containsExactly(a, b);
	}

	@Test
	void aTimeoutDoesNotTryOtherAddresses() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		resolver.behaviour = host -> List.of(FakeHostResolver.PUBLIC, FakeWebhookInfra.ip("2606:4700:4700::1111"));
		sender.behaviour = r -> WebhookSendResult.timeout();
		assertThat(handler.handle(job(t))).isEqualTo(JobOutcome.retry("TIMEOUT"));
		assertThat(sender.requests).hasSize(1);
	}

	@Test
	void allowPrivateAddressesIsAnExplicitDevelopmentOverride() {
		Merchant m = configured("https://localhost:8443/hook", SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		resolver.behaviour = host -> List.of(FakeWebhookInfra.ip("127.0.0.1"));
		assertThat(handler.handle(job(t))).isEqualTo(JobOutcome.retry("BLOCKED_ADDRESS"));

		WebhookJobHandler dev = handler(new WebhookProperties(true, 8, Duration.ofSeconds(3), Duration.ofSeconds(5), 8192));
		assertThat(dev.handle(job(t)).kind()).isEqualTo(JobOutcome.Kind.DONE);
		assertThat(sender.requests).hasSize(1);
	}

	@Test
	void anUndecryptableSecretRetriesWithoutLeakingAnything() {
		Merchant m = merchantWithAdapter();
		com.kodicia.billing.configurations.domain.TenantSettings s = com.kodicia.billing.configurations.domain.TenantSettings
				.create(m.tenant().getId());
		s.replace(URL, null);
		s.rotateWebhookSecret(cipher.encrypt("x").substring(0, 10) + "!!notbase64");
		settingsRepository.saveAndFlush(s);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);

		JobOutcome outcome = handler.handle(job(t));

		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.RETRY);
		assertThat(outcome.reason()).isEqualTo("SECRET_UNAVAILABLE");
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void aSecretEncryptedWithAnUnknownKeyIdRetriesAsSecretUnavailableAndSendsNothing() {
		Merchant m = merchantWithAdapter();
		com.kodicia.billing.configurations.domain.TenantSettings s = com.kodicia.billing.configurations.domain.TenantSettings
				.create(m.tenant().getId());
		s.replace(URL, null);
		s.rotateWebhookSecret(com.kodicia.billing.crypto.LegacyCiphertexts.underUnknownKey("whsec_SENTINELUNKNOWN"));
		settingsRepository.saveAndFlush(s);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);

		JobOutcome outcome = handler.handle(job(t));

		assertThat(outcome.kind()).isEqualTo(JobOutcome.Kind.RETRY);
		assertThat(outcome.reason()).isEqualTo("SECRET_UNAVAILABLE");
		assertThat(sender.requests).isEmpty();
	}

	@Test
	void reasonsNeverContainTheUrlTheSecretOrTheResponse() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		List<WebhookSendResult> results = List.of(WebhookSendResult.response(503), WebhookSendResult.timeout(),
				WebhookSendResult.connectionError());
		for (WebhookSendResult result : results) {
			sender.behaviour = r -> result;
			String reason = handler.handle(job(t)).reason();
			assertThat(reason).doesNotContain("hooks.example.com").doesNotContain("private").doesNotContain(SECRET)
					.matches("[A-Z_0-9]+");
		}
		assertThat(handler.toString()).doesNotContain(SECRET);
	}

	@Test
	void theHandlerNeverTouchesTheTransactionOrItsStatus() {
		Merchant m = configured(URL, SECRET);
		Transaction t = finalTransaction(m, TransactionStatus.APPROVED);
		Long version = t.getVersion();
		sender.behaviour = r -> WebhookSendResult.response(500);
		handler.handle(job(t));
		handler.onExhausted(job(t));
		Transaction after = transactions.findById(t.getId()).orElseThrow();
		assertThat(after.getStatus()).isEqualTo(TransactionStatus.APPROVED);
		assertThat(after.getVersion()).isEqualTo(version);
	}

	@Test
	void secretsAreStoredEncryptedNotAsPlaintext() {
		Merchant m = configured(URL, SECRET);
		String stored = jdbc.queryForObject("select webhook_secret_encrypted from tenant_settings where tenant_id = ?",
				String.class, m.tenant().getId());
		assertThat(stored).isNotBlank().doesNotContain(SECRET).isNotEqualTo(SECRET);
		assertThat(((CredentialsCipher) cipher).decrypt(stored)).isEqualTo(SECRET);
	}
}
