package com.kodicia.billing.transactions.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** What the widget must do next to complete a link-based payment. */
@Schema(description = "A step the widget must perform for the customer to pay.")
public record PaymentAction(
		@Schema(description = "OPEN_URL: open `url` in a NEW window or tab (never inside an iframe).", allowableValues = {
				"OPEN_URL" }, example = "OPEN_URL") String type,
		@Schema(description = "The payment page to open (https).", example = "https://payp.page.link/aYu55") String url,
		@Schema(description = "When the link stops working (ISO-8601, UTC).") Instant expiresAt) {

	public static final String OPEN_URL = "OPEN_URL";

	public static PaymentAction openUrl(String url, Instant expiresAt) {
		return new PaymentAction(OPEN_URL, url, expiresAt);
	}
}
