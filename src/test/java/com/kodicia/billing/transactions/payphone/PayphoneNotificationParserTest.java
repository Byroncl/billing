package com.kodicia.billing.transactions.payphone;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The tolerant reader of Payphone's notification body: it reads only the client reference and the fixed status code, ignores
 * everything else (personal data included) and never keeps or reports any other value.
 */
class PayphoneNotificationParserTest {

	private static Optional<PayphoneNotificationParser.Notification> parse(String json) {
		return PayphoneNotificationParser.parse(json.getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void readsTheReferenceAndTheFixedStatusCode() {
		var n = parse("{\"ClientTransactionId\":\"ABCDEFGHIJKLMN\",\"StatusCode\":3}").orElseThrow();

		assertThat(n.clientTransactionId()).isEqualTo("ABCDEFGHIJKLMN");
		assertThat(n.providerStatus()).isEqualTo("3");
		assertThat(parse("{\"ClientTransactionId\":\"A\",\"StatusCode\":2}").orElseThrow().providerStatus()).isEqualTo("2");
	}

	@Test
	void keysAreCaseInsensitiveAndOrderDoesNotMatter() {
		var n = parse("{\"statuscode\":2,\"CLIENTTRANSACTIONID\":\"REF1\"}").orElseThrow();

		assertThat(n.clientTransactionId()).isEqualTo("REF1");
		assertThat(n.providerStatus()).isEqualTo("2");
	}

	@Test
	void everythingElseIsSkippedWhateverItsShape() {
		var n = parse("{\"Email\":\"a@b.c\",\"Products\":[{\"Name\":\"x\",\"Tags\":[1,[2,[3]]]}],\"Nested\":{\"ClientTransactionId\":\"WRONG\","
				+ "\"StatusCode\":3},\"ClientTransactionId\":\"RIGHT\",\"Amount\":10.5,\"Flag\":true,\"Nothing\":null}")
				.orElseThrow();

		assertThat(n.clientTransactionId()).as("only the top-level field counts").isEqualTo("RIGHT");
		assertThat(n.providerStatus()).as("a nested StatusCode is not the notification's").isNull();
	}

	@Test
	void onlyTwoAndThreeAreKnownStatusCodes() {
		for (String status : List.of("1", "0", "4", "-3", "33", "3.0", "3.5", "\"approved\"", "\"\"", "null", "true", "[3]",
				"{\"a\":3}", "99999999999999999999")) {
			var n = parse("{\"ClientTransactionId\":\"R\",\"StatusCode\":" + status + "}").orElseThrow();
			assertThat(n.providerStatus()).as("StatusCode " + status).isNull();
		}
		assertThat(parse("{\"ClientTransactionId\":\"R\",\"StatusCode\":\"3\"}").orElseThrow().providerStatus()).isEqualTo("3");
		assertThat(parse("{\"ClientTransactionId\":\"R\"}").orElseThrow().providerStatus()).isNull();
	}

	@Test
	void aMissingBlankOrNonTextReferenceIsAbsent() {
		for (String ref : List.of("\"\"", "\"   \"", "null", "123", "true", "[\"x\"]", "{\"a\":1}")) {
			var n = parse("{\"ClientTransactionId\":" + ref + ",\"StatusCode\":3}").orElseThrow();
			assertThat(n.clientTransactionId()).as("reference " + ref).isNull();
		}
		assertThat(parse("{}").orElseThrow().clientTransactionId()).isNull();
	}

	@Test
	void theReferenceIsStrippedAndAnOverlongOneIsKeptJustLongEnoughToNeverMatch() {
		assertThat(parse("{\"ClientTransactionId\":\"  REF1 \"}").orElseThrow().clientTransactionId()).isEqualTo("REF1");
		assertThat(parse("{\"ClientTransactionId\":\"" + "R".repeat(5000) + "\"}").orElseThrow().clientTransactionId())
				.as("longer than any reference we ever issue: cut to 101 characters, which can never match one").hasSize(101);
		assertThat(parse("{\"ClientTransactionId\":\"" + "R".repeat(100) + "\"}").orElseThrow().clientTransactionId())
				.hasSize(100);
	}

	@Test
	void malformedInputIsEmpty() {
		for (String bad : List.of("", "   ", "{", "}", "not json", "[1,2]", "\"text\"", "42", "null", "true", "{\"a\":1}x",
				"{\"a\":1}{\"b\":2}", "{\"ClientTransactionId\":", "{\"ClientTransactionId\":\"A\",}", "{\"a\" 1}",
				"{'ClientTransactionId':'A'}", "{\"ClientTransactionId\":\"unterminated}")) {
			assertThat(parse(bad)).as("input: " + bad).isEmpty();
		}
		assertThat(PayphoneNotificationParser.parse(new byte[0])).isEmpty();
		assertThat(PayphoneNotificationParser.parse(new byte[] { (byte) 0xff, (byte) 0xfe, 0x00 })).isEmpty();
	}

	@Test
	void deeplyNestedInputIsMalformedNotAnError() {
		String deep = "{\"x\":" + "[".repeat(5000) + "]".repeat(5000) + "}";

		assertThat(parse(deep)).isEmpty();
	}

	@Test
	void theResultNeverCarriesOtherValues() {
		var n = parse("{\"Email\":\"PIISENT@x.test\",\"ClientTransactionId\":\"REF\",\"Document\":\"PIISENT\",\"StatusCode\":3}")
				.orElseThrow();

		assertThat(n.toString()).doesNotContain("PIISENT");
		assertThat(n.getClass().getRecordComponents()).extracting(c -> c.getName())
				.containsExactly("clientTransactionId", "providerStatus");
	}
}
