package com.kodicia.billing.transactions.payphone;

import com.kodicia.billing.observability.KodiciaMetrics;
import com.kodicia.billing.observability.ProviderOutcome;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Minimal Payphone HTTP client (JDK {@link HttpClient}: 5 s connect, 10 s request, redirects never followed). It talks
 * ONLY to the configured base URL. The token is used for the Authorization header and nowhere else: it is never logged
 * and never part of an exception message, and neither are response bodies.
 */
@org.springframework.stereotype.Component
public class PayphoneApi {

	private static final Logger log = LoggerFactory.getLogger(PayphoneApi.class);
	private static final JsonMapper MAPPER = JsonMapper.builder().build();
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
	private static final String OP_LOOKUP = "lookup_sale";

	/** Body of {@code POST /api/Links}; amounts are integer cents. Field names are Payphone's. */
	public record LinkRequest(long amount, long amountWithoutTax, long amountWithTax, long tax, long service, long tip,
			String currency, String reference, String clientTransactionId, String storeId, String additionalData,
			boolean oneTime, int expireIn, boolean isAmountEditable) {
	}

	/** The fields of a sale that matter here; any may be null when Payphone omits them. */
	public record SaleStatus(Integer statusCode, String transactionStatus, String transactionId) {
	}

	/** Result of a status query: the HTTP status and the sale (null when Payphone knows no such sale yet). */
	public record SaleLookup(int httpStatus, SaleStatus sale) {
	}

	private final HttpClient client;
	private final String baseUrl;

	public PayphoneApi(PayphoneProperties properties) {
		this.baseUrl = properties.baseUrl().endsWith("/") ? properties.baseUrl().substring(0, properties.baseUrl().length() - 1)
				: properties.baseUrl();
		this.client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).followRedirects(HttpClient.Redirect.NEVER)
				.build();
	}

	/** Creates a payment link and returns the URL string Payphone answered (not yet validated). */
	public String createLink(String token, LinkRequest request) {
		String json = MAPPER.writeValueAsString(request);
		HttpRequest http = HttpRequest.newBuilder(URI.create(baseUrl + "/api/Links")).timeout(REQUEST_TIMEOUT)
				.header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
				.header("Accept", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
		HttpResponse<String> response = send(http, "create_link");
		int status = response.statusCode();
		if (status / 100 != 2) {
			throw failure("link request", status);
		}
		String body = response.body() == null ? "" : response.body().strip();
		if (body.length() >= 2 && body.startsWith("\"") && body.endsWith("\"")) {
			body = body.substring(1, body.length() - 1);
		}
		if (body.isBlank()) {
			throw new PayphoneException("Payphone answered the link request without a URL");
		}
		return body;
	}

	/** Looks a sale up by the client transaction id we sent (our short ref). */
	public SaleLookup lookupByClientRef(String token, String clientRef) {
		String path = "/api/Sale/client/" + URLEncoder.encode(clientRef, StandardCharsets.UTF_8);
		HttpRequest http = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(REQUEST_TIMEOUT)
				.header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
				.header("Accept", "application/json").GET().build();
		HttpResponse<String> response = send(http, OP_LOOKUP);
		int status = response.statusCode();
		if (status == 404 || status == 400) {
			// Unverified against the real API: a link not paid yet is expected to answer one of these.
			return new SaleLookup(status, null);
		}
		if (status / 100 != 2) {
			throw failure("status query", status);
		}
		return new SaleLookup(status, parseSale(response.body()));
	}

	/**
	 * Reverses a sale by the client transaction id we sent (our short ref): {@code POST /api/Reverse/Client} with the body
	 * {@code {"clientId": ref}}, authorized with the tenant's own token (it must be the token that created the sale). UNVERIFIED
	 * against the real service: this follows only what the public documentation says (success is the boolean {@code true}, failures
	 * are {@code {message, errorCode}}, the reversal is only possible the same day until 20:00 Ecuador time).
	 *
	 * @return true when Payphone reversed the sale; false when it refused for good: an HTTP 4xx (invalid reference, credentials
	 *         rejected, window closed), a {@code false} answer or a body carrying an {@code errorCode}. Neither the message nor any
	 *         other text of the answer is read into the result, logged or stored.
	 * @throws PayphoneException when the outcome is unknown or temporary: HTTP 429, 408 or 5xx, a timeout or connection failure, an
	 *         unreadable or unexpected answer. The caller retries.
	 */
	public boolean reverseByClientRef(String token, String clientRef) {
		String json = MAPPER.writeValueAsString(Map.of("clientId", clientRef));
		HttpRequest http = HttpRequest.newBuilder(URI.create(baseUrl + "/api/Reverse/Client")).timeout(REQUEST_TIMEOUT)
				.header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
				.header("Accept", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
		HttpResponse<String> response = send(http, "reverse");
		int status = response.statusCode();
		if (status == 429 || status == 408 || status / 100 == 5) {
			throw failure("reversal", status);
		}
		if (status / 100 == 4) {
			if (status == 401 || status == 403) {
				log.warn("Payphone rejected the credentials (HTTP {}) on a reversal: check the tenant's Payphone gateway configuration",
						status);
			}
			return false;
		}
		if (status / 100 != 2) {
			throw failure("reversal", status);
		}
		return parseReversal(response.body());
	}

	public Optional<SaleStatus> findByClientRef(String token, String clientRef) {
		return Optional.ofNullable(lookupByClientRef(token, clientRef).sale());
	}

	private HttpResponse<String> send(HttpRequest request, String operation) {
		long started = System.nanoTime();
		String outcome = ProviderOutcome.ERROR;
		try {
			HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			int status = response.statusCode();
			// A sale not found yet (404/400 on the status query) is the expected answer, not a failed call.
			outcome = OP_LOOKUP.equals(operation) && (status == 404 || status == 400) ? ProviderOutcome.OK
					: ProviderOutcome.ofStatus(status);
			return response;
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new PayphoneException("Payphone call was interrupted");
		}
		catch (IOException | RuntimeException e) {
			outcome = ProviderOutcome.ofFailure(e);
			// Only a fixed text: the exception message may carry the URL or other detail.
			throw new PayphoneException("Payphone could not be reached");
		}
		finally {
			KodiciaMetrics.providerCall("payphone", operation, outcome, System.nanoTime() - started);
		}
	}

	private static PayphoneException failure(String what, int status) {
		if (status == 401 || status == 403) {
			log.warn("Payphone rejected the credentials (HTTP {}) on a {}: check the tenant's Payphone gateway configuration",
					status, what);
			return new PayphoneException("Payphone rejected the credentials (HTTP " + status + ")", true);
		}
		// HTTP 429 is Payphone's rate limit (the docs name no other signal and no message): flagged, with the same fixed text as
		// any other status; the shared code treats it as transient and logs it once per window without any provider text.
		return new PayphoneException("Payphone answered the " + what + " with HTTP " + status, false, status == 429);
	}

	/** The answer of a 2xx reversal: the boolean true (done) or false (refused), or an object with an errorCode (refused). */
	private static boolean parseReversal(String body) {
		if (body == null || body.isBlank()) {
			throw new PayphoneException("Payphone answered the reversal without a body");
		}
		JsonNode root;
		try {
			root = MAPPER.readTree(body);
		}
		catch (RuntimeException e) {
			throw new PayphoneException("Payphone answered the reversal with an unreadable body");
		}
		if (root != null && root.isBoolean()) {
			return root.asBoolean();
		}
		if (root != null && root.isObject() && field(root, "errorCode") != null) {
			return false;
		}
		throw new PayphoneException("Payphone answered the reversal with an unexpected body");
	}

	private static SaleStatus parseSale(String body) {
		if (body == null || body.isBlank()) {
			throw new PayphoneException("Payphone answered the status query without a body");
		}
		JsonNode root;
		try {
			root = MAPPER.readTree(body);
		}
		catch (RuntimeException e) {
			throw new PayphoneException("Payphone answered the status query with an unreadable body");
		}
		if (root != null && root.isArray()) {
			root = root.isEmpty() ? null : root.get(0);
		}
		if (root == null || !root.isObject()) {
			throw new PayphoneException("Payphone answered the status query with an unexpected body");
		}
		return new SaleStatus(intValue(field(root, "statusCode")), textValue(field(root, "transactionStatus")),
				textValue(field(root, "transactionId")));
	}

	/** Case-insensitive property lookup (the docs show camelCase, the notification PascalCase). */
	private static JsonNode field(JsonNode object, String name) {
		Iterator<Map.Entry<String, JsonNode>> it = object.properties().iterator();
		while (it.hasNext()) {
			Map.Entry<String, JsonNode> entry = it.next();
			if (entry.getKey().equalsIgnoreCase(name)) {
				return entry.getValue();
			}
		}
		return null;
	}

	private static Integer intValue(JsonNode node) {
		if (node == null || node.isNull()) {
			return null;
		}
		if (node.isIntegralNumber()) {
			return node.asInt();
		}
		if (node.isString()) {
			try {
				return Integer.valueOf(node.asString().strip());
			}
			catch (NumberFormatException e) {
				return null;
			}
		}
		return null;
	}

	private static String textValue(JsonNode node) {
		if (node == null || node.isNull() || node.isObject() || node.isArray()) {
			return null;
		}
		String text = node.asString();
		return text == null || text.isBlank() ? null : text.strip();
	}
}
