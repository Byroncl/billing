package com.kodicia.billing.transactions.payphone;

import static org.junit.jupiter.api.Assertions.fail;

import com.kodicia.billing.transactions.adapter.InitiationRequest;
import com.kodicia.billing.transactions.adapter.InitiationResult;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * OPT-IN live smoke test against the REAL Payphone API. It never runs by accident: it needs the system property
 * {@code payphone.live=true} (the default suite and the postgres group do not set it, so it is skipped there) AND the
 * environment variables {@code TOKEN_PAYPHONE} and {@code STORE_ID_PAYPHONE}. It creates one 1-cent link, prints ONLY
 * the URL, then queries the sale by the same client id and prints ONLY the HTTP status and the status fields. The token
 * and the response bodies are never printed.
 *
 * <p>Run (the user, with his own variables):
 * {@code TOKEN_PAYPHONE=... STORE_ID_PAYPHONE=... ./mvnw -B test -Dtest=PayphoneLiveSmokeTest -Dpayphone.live=true
 * -Dgroups=payphone-live -DexcludedGroups=}
 */
@Tag("payphone-live")
@EnabledIfSystemProperty(named = "payphone.live", matches = "true")
class PayphoneLiveSmokeTest {

	@Test
	void createsARealOneCentLinkAndQueriesItsStatus() {
		String token = System.getenv("TOKEN_PAYPHONE");
		String storeId = System.getenv("STORE_ID_PAYPHONE");
		if (token == null || token.isBlank() || storeId == null || storeId.isBlank()) {
			fail("Refusing to run: set the environment variables TOKEN_PAYPHONE and STORE_ID_PAYPHONE.");
		}
		PayphoneProperties props = new PayphoneProperties(null, 1, null, null);
		PayphoneApi api = new PayphoneApi(props);
		PayphoneGatewayAdapter adapter = new PayphoneGatewayAdapter(api, props, Clock.systemUTC());
		String credentials = PayphoneCredentials.toJson(token, storeId);
		String clientRef = ClientRefs.generate();

		InitiationResult link = adapter.initiate(new InitiationRequest(UUID.randomUUID(), clientRef,
				new BigDecimal("0.01"), "USD", "Kodicia smoke test", credentials));
		System.out.println("PAYPHONE_LIVE link url: " + link.url());

		PayphoneApi.SaleLookup lookup = api.lookupByClientRef(token, clientRef);
		PayphoneApi.SaleStatus sale = lookup.sale();
		System.out.println("PAYPHONE_LIVE status query: http=" + lookup.httpStatus() + " statusCode="
				+ (sale == null ? "none" : sale.statusCode()) + " transactionStatus="
				+ (sale == null ? "none" : sale.transactionStatus()));
	}
}
