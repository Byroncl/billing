package com.kodicia.billing.transactions.payphone;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Documentation-only shapes of the Payphone notification endpoint (never instantiated, never used to read or write a body: the
 * endpoint reads a stream and answers a hand-built string). The request lists ONLY the two fields the endpoint reads; the
 * notification carries many more, personal ones included, and they are discarded unread.
 */
final class PayphoneNotificationDoc {

	private PayphoneNotificationDoc() {
	}

	@Schema(name = "PayphoneNotificationRequest", description = "What the endpoint reads of Payphone's notification. Every other field "
			+ "of the body is ignored and discarded unread.")
	record Request(
			@JsonProperty("ClientTransactionId") @Schema(description = "The reference we sent to Payphone for the payment (the "
					+ "`clientTransactionId` of the payment link). Required: blank or missing is answered 444.", example = "aB3dE5gH7jK9mN") String clientTransactionId,
			@JsonProperty("StatusCode") @Schema(description = "Payphone's status: 2 canceled, 3 approved. Informational only: it is "
					+ "never applied, any other value is ignored.", example = "3", nullable = true) Integer statusCode) {
	}

	@Schema(name = "PayphoneNotificationAnswer", description = "The answer Payphone documents, always with HTTP 200.")
	record Reply(
			@JsonProperty("Response") @Schema(description = "true when the notification was accepted.", example = "true") boolean response,
			@JsonProperty("ErrorCode") @Schema(description = "`000` accepted, `111` body could not be read, `222` unexpected error, "
					+ "`444` client reference missing, `666` unknown endpoint key, `777` gateway disabled or inactive.", example = "000", allowableValues = {
							"000", "111", "222", "444", "666", "777" }) String errorCode) {
	}
}
