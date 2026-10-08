package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;
import com.kodicia.billing.shared.MainProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The admin side of the notification endpoint while {@code kodicia.public-base-url} is NOT configured (the default): no
 * URL is ever built, the view says what is missing, and the key is still generated so the URL appears once the property is set.
 */
public class GatewayNotificationUnsetTest extends GatewayNotificationAdminBase {

	@Test
	void theViewOmitsTheUrlAndCarriesAHintNamingTheProperty() throws Exception {
		Merchant m = payphoneMerchant();

		JsonNode view = json(view(m));

		assertThat(view.has("notificationUrl")).isFalse();
		assertThat(view.get("notificationUrlHint").asString()).contains("kodicia.public-base-url").contains("https");
	}

	@Test
	void rotatingStillGeneratesTheKeyButShowsNoUrl() throws Exception {
		Merchant m = payphoneMerchant();

		JsonNode body = json(rotate(m));

		assertThat(body.has("notificationUrl")).isFalse();
		assertThat(body.get("notificationUrlHint").asString()).contains("kodicia.public-base-url");
		assertThat(storedKey(m)).matches("[A-Za-z0-9_-]{43}");
		String raw = body.toString();
		assertThat(raw).doesNotContain(storedKey(m));
	}

	@Test
	void aGatewayWithoutTheCapabilityShowsNeitherFieldNorHint() throws Exception {
		Merchant m = merchant(ApiKeyScope.TRANSACTIONS_READ);

		JsonNode view = json(view(m));

		assertThat(view.has("notificationUrl")).isFalse();
		assertThat(view.has("notificationUrlHint")).isFalse();
		rotate(m).andExpect(status().isUnprocessableEntity());
	}

	@Test
	void theMainConfigurationFileDoesNotSetTheProperty() throws Exception {
		assertThat(MainProperties.load().getProperty("kodicia.public-base-url", "")).isBlank();
		List<String> lines = Files.readAllLines(Path.of("src", "main", "resources", "application.properties"));
		assertThat(lines).anyMatch(l -> l.contains("kodicia.public-base-url"));
		assertThat(lines).as("documented but never set to a value").noneMatch(l -> l.matches("\\s*kodicia\\.public-base-url\\s*=\\s*\\S.*"));
	}

	@Test
	void theMainConfigurationListsTheWebhooksDocumentationSource() throws Exception {
		var main = MainProperties.load();
		List<String> urls = main.stringPropertyNames().stream().filter(k -> k.matches("scalar\\.sources\\[\\d+]\\.url"))
				.map(main::getProperty).toList();

		assertThat(urls).contains("/v3/api-docs/webhooks", "/v3/api-docs/merchant", "/v3/api-docs/widget",
				"/v3/api-docs/admin", "/v3/api-docs/auth");
		String index = main.stringPropertyNames().stream().filter(k -> k.matches("scalar\\.sources\\[\\d+]\\.url"))
				.filter(k -> "/v3/api-docs/webhooks".equals(main.getProperty(k))).findFirst().orElseThrow()
				.replace(".url", "");
		assertThat(main.getProperty(index + ".slug")).isEqualTo("webhooks");
		assertThat(main.getProperty(index + ".title")).isNotBlank();
	}
}
