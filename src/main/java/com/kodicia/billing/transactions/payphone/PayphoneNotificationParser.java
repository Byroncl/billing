package com.kodicia.billing.transactions.payphone;

import java.util.Optional;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.json.JsonFactory;

/**
 * The tolerant reader of Payphone's notification body, and the ONLY code that knows its shape. It reads two top-level fields and
 * nothing else: {@code ClientTransactionId} (the reference we sent) and {@code StatusCode} (kept only when it is 2 or 3). Keys are
 * matched case-insensitively, every other field, whatever its type or depth, is skipped token by token and never turned into a
 * value: the body carries personal data (email, phone, document, bin, card data, authorization code) that must not be held, stored,
 * logged or echoed. It is a streaming reader on purpose, so nothing but the two values is ever materialised, and every failure
 * message of the JSON library (which may quote the input) is dropped on the spot.
 */
final class PayphoneNotificationParser {

	/** What a notification carries that this application uses; every other value was discarded while reading. */
	record Notification(String clientTransactionId, String providerStatus) {
	}

	/** The longest reference we ever issue (the stored column holds 15, the cap is generous): a longer value can only be unknown. */
	static final int MAX_REFERENCE_CHARS = 100;

	private static final JsonFactory FACTORY = JsonFactory.builder().build();

	private PayphoneNotificationParser() {
	}

	/**
	 * @return the notification, or empty when the body is not one JSON object (malformed, truncated, trailing data, an array or a
	 *         scalar, nested too deeply, not UTF-8). A missing, blank or non-text reference is a present notification whose
	 *         {@code clientTransactionId} is null; an overlong one is kept cut to 101 characters, an unknown reference.
	 */
	static Optional<Notification> parse(byte[] body) {
		if (body == null || body.length == 0) {
			return Optional.empty();
		}
		try (JsonParser parser = FACTORY.createParser(ObjectReadContext.empty(), body)) {
			if (parser.nextToken() != JsonToken.START_OBJECT) {
				return Optional.empty();
			}
			String reference = null;
			String status = null;
			while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
				String name = parser.currentName();
				JsonToken value = parser.nextToken();
				if ("ClientTransactionId".equalsIgnoreCase(name)) {
					reference = reference(parser, value);
				}
				else if ("StatusCode".equalsIgnoreCase(name)) {
					status = status(parser, value);
				}
				else {
					parser.skipChildren();
				}
			}
			if (parser.currentToken() != JsonToken.END_OBJECT || parser.nextToken() != null) {
				return Optional.empty();
			}
			return Optional.of(new Notification(reference, status));
		}
		catch (RuntimeException e) {
			// Deliberately not kept, not logged: the message of a parse failure can quote the body.
			return Optional.empty();
		}
	}

	private static String reference(JsonParser parser, JsonToken value) {
		if (value != JsonToken.VALUE_STRING) {
			parser.skipChildren();
			return null;
		}
		String text = parser.getString().strip();
		if (text.isEmpty()) {
			return null;
		}
		// Longer than any reference we issue: it is an unknown reference, never a missing one. Cut just past the longest issued length so a
		// huge value is not carried around, while the result can still never equal (or be a prefix-collision of) a real reference.
		return text.length() > MAX_REFERENCE_CHARS ? text.substring(0, MAX_REFERENCE_CHARS + 1) : text;
	}

	/** The fixed provider code: 2 (canceled) or 3 (approved), as an integer or the same digit as text; anything else is absent. */
	private static String status(JsonParser parser, JsonToken value) {
		String code = null;
		if (value == JsonToken.VALUE_NUMBER_INT && parser.getNumberType() == JsonParser.NumberType.INT) {
			code = String.valueOf(parser.getIntValue());
		}
		else if (value == JsonToken.VALUE_STRING) {
			code = parser.getString().strip();
		}
		else {
			parser.skipChildren();
		}
		return "2".equals(code) || "3".equals(code) ? code : null;
	}
}
