package com.kodicia.billing.transactions.payphone;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.repository.TenantGatewayRepository;
import com.kodicia.billing.shared.DatabaseFailures;
import com.kodicia.billing.transactions.service.ProviderHints;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public endpoint Payphone calls with its "notificacion externa": {@code POST /api/v1/webhooks/payphone/{endpointKey}/NotificacionPago}.
 * Public by Payphone's design (it sends no token, header or signature), so the notification is a HINT and nothing more: it is never
 * trusted and never applied, it only makes the check of that transaction happen now ({@link ProviderHints}), and that check is made by
 * us, server to server, with the tenant's own token.
 *
 * <p>This class and {@link PayphoneNotificationParser} are the only code that knows the payload. The answer is always the JSON
 * {@code {"Response": true|false, "ErrorCode": "<code>"}} Payphone documents, with HTTP 200: {@code 000} accepted (also for a
 * reference we do not know and for a transaction already settled, so nothing reveals what exists and replays are idempotent),
 * {@code 111} the body could not be read (malformed JSON, not one object, or larger than {@value #MAX_BODY_BYTES} bytes), {@code 222} an
 * unexpected error (no detail), {@code 444} the client reference is missing or blank, {@code 666} the endpoint key is unknown,
 * {@code 777} the gateway is disabled or inactive. The key is checked first, so an unknown key is {@code 666} whatever the body is. A
 * database outage is the standard 503 problem (Payphone's retry policy is undocumented), never an exception-driven 5xx for bad input.
 * There is no {@code 333}: a duplicate is simply accepted again and does nothing.
 *
 * <p>Personal data: the body (email, phone, document, bin, card data, authorization code, ...) is read as a stream, only the reference
 * and the 2/3 status code are taken, and nothing else is kept, stored, logged or answered. The only log line is the answer code.
 */
@Tag(name = "Payphone notification", description = "The external notification Payphone sends when a payment is approved.")
@RestController
public class PayphoneNotificationController {

	/** The largest body read; anything bigger is answered 111 without being parsed. */
	static final int MAX_BODY_BYTES = 16 * 1024;

	static final String PATH = "/api/v1/webhooks/payphone/{endpointKey}/" + PayphoneGatewayAdapter.NOTIFICATION_PATH_SUFFIX;

	/** The longest endpoint key ever issued (the column holds 64 characters): anything longer is unknown without a lookup. */
	private static final int MAX_KEY_CHARS = 64;

	private static final Logger LOG = LoggerFactory.getLogger(PayphoneNotificationController.class);

	/** Payphone's documented answers: the JSON is built by hand so the keys and their casing can never drift. */
	enum Answer {
		OK(true, "000"), DESERIALIZATION_FAILED(false, "111"), UNEXPECTED(false, "222"), REQUIRED_FIELD_MISSING(false, "444"),
		UNKNOWN_ENDPOINT(false, "666"), GATEWAY_INACTIVE(false, "777");

		private final String json;
		private final String code;

		Answer(boolean response, String code) {
			this.code = code;
			this.json = "{\"Response\":" + response + ",\"ErrorCode\":\"" + code + "\"}";
		}

		String json() {
			return json;
		}

		String code() {
			return code;
		}
	}

	private final TenantGatewayRepository tenantGateways;
	private final ProviderHints hints;

	public PayphoneNotificationController(TenantGatewayRepository tenantGateways, ProviderHints hints) {
		this.tenantGateways = tenantGateways;
		this.hints = hints;
	}

	@PostMapping(path = PATH)
	@Operation(summary = "Receive Payphone's payment notification", description = "Called by Payphone, never by a merchant or a "
			+ "customer. **Unauthenticated by Payphone's own design** (no token, header or signature exists), so a notification is "
			+ "only a **hint** and its content is never trusted: it can at worst make the check of that transaction happen now. "
			+ "The backend then asks Payphone itself (server to server, with the tenant's own token) and only that answer can change "
			+ "a status; the notification body is read for the client reference and the 2/3 status code and everything else in it "
			+ "(email, phone, document, card data, ...) is discarded unread. Polling stays the fallback: notifications are sent only "
			+ "for approvals and their delivery is not guaranteed.\n\n"
			+ "`{endpointKey}` is a random key generated per tenant gateway (platform API, `POST .../notification-key`); it identifies "
			+ "the gateway whose token is used, it is not proof of authenticity. Payphone requires **https** with a valid certificate "
			+ "and a method named `NotificacionPago`.\n\n"
			+ "The answer is always HTTP 200 with the JSON Payphone documents: `000` accepted (also for an unknown reference and for "
			+ "a transaction already settled: duplicates and replays are idempotent and nothing reveals what exists), `111` the body "
			+ "could not be read (malformed JSON or larger than 16 KB), `222` unexpected error, `444` the client reference is missing "
			+ "or blank, `666` the endpoint key is unknown, `777` the gateway is disabled or inactive. A database outage answers the "
			+ "standard 503.")
	@io.swagger.v3.oas.annotations.parameters.RequestBody(description = "Payphone's notification. Only `ClientTransactionId` "
			+ "and `StatusCode` are read; every other field is ignored and discarded.", content = @Content(mediaType = "application/json", schema = @Schema(implementation = PayphoneNotificationDoc.Request.class)))
	@ApiResponse(responseCode = "200", description = "The documented answer, success or failure (see the codes above).", content = @Content(mediaType = "application/json", schema = @Schema(implementation = PayphoneNotificationDoc.Reply.class), examples = {
			@ExampleObject(name = "accepted", value = "{\"Response\":true,\"ErrorCode\":\"000\"}"),
			@ExampleObject(name = "unknown endpoint key", value = "{\"Response\":false,\"ErrorCode\":\"666\"}"),
			@ExampleObject(name = "gateway disabled or inactive", value = "{\"Response\":false,\"ErrorCode\":\"777\"}"),
			@ExampleObject(name = "client reference missing", value = "{\"Response\":false,\"ErrorCode\":\"444\"}"),
			@ExampleObject(name = "body could not be read", value = "{\"Response\":false,\"ErrorCode\":\"111\"}"),
			@ExampleObject(name = "unexpected error", value = "{\"Response\":false,\"ErrorCode\":\"222\"}") }))
	public ResponseEntity<String> receive(
			@Parameter(description = "The endpoint key of the tenant gateway, as shown in its notification URL.") @PathVariable String endpointKey,
			HttpServletRequest request) {
		Answer answer = handle(endpointKey, request);
		LOG.debug("Provider notification answered {}", answer.code());
		return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(answer.json());
	}

	private Answer handle(String endpointKey, HttpServletRequest request) {
		try {
			if (endpointKey.length() > MAX_KEY_CHARS) {
				return Answer.UNKNOWN_ENDPOINT;
			}
			Optional<TenantGateway> found = tenantGateways.findByNotificationKey(endpointKey)
					.filter(tg -> PayphoneGatewayAdapter.CODE.equals(tg.getGateway().getCode()));
			if (found.isEmpty()) {
				return Answer.UNKNOWN_ENDPOINT;
			}
			TenantGateway gateway = found.get();
			if (!gateway.isEnabled() || !gateway.getGateway().isActive()) {
				return Answer.GATEWAY_INACTIVE;
			}
			byte[] body = readBounded(request);
			if (body == null) {
				return Answer.DESERIALIZATION_FAILED;
			}
			Optional<PayphoneNotificationParser.Notification> notification = PayphoneNotificationParser.parse(body);
			if (notification.isEmpty()) {
				return Answer.DESERIALIZATION_FAILED;
			}
			if (notification.get().clientTransactionId() == null) {
				return Answer.REQUIRED_FIELD_MISSING;
			}
			hints.notified(gateway, notification.get().clientTransactionId(), notification.get().providerStatus());
			return Answer.OK;
		}
		catch (RuntimeException e) {
			if (DatabaseFailures.isConnectionFailure(e)) {
				throw e;
			}
			if (e instanceof PessimisticLockingFailureException || e instanceof OptimisticLockingFailureException) {
				// Someone else (a worker, another notification) is handling that very transaction right now: the hint is served.
				return Answer.OK;
			}
			LOG.debug("Provider notification failed: {}", e.getClass().getSimpleName());
			return Answer.UNEXPECTED;
		}
	}

	/** The body, or null when it is larger than {@link #MAX_BODY_BYTES} or cannot be read. At most one byte more than the cap is read. */
	private static byte[] readBounded(HttpServletRequest request) {
		if (request.getContentLengthLong() > MAX_BODY_BYTES) {
			return null;
		}
		try {
			byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
			return body.length > MAX_BODY_BYTES ? null : body;
		}
		catch (IOException e) {
			return null;
		}
	}
}
