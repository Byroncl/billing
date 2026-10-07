package com.kodicia.billing.docs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.gateways.domain.Capability;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Gateway capabilities in the Scalar groups: catalog and tenant fields, the merchant endpoint and widget features. */
@SpringBootTest
@AutoConfigureMockMvc
class GatewayCapabilitiesDocsTest {

	private static final String MERCHANT_GATEWAYS = "/paths/~1api~1v1~1merchant~1gateways/get";

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode doc(String group) throws Exception {
		return json.readTree(mvc.perform(get("/v3/api-docs/" + group)).andExpect(status().isOk()).andReturn()
				.getResponse().getContentAsString());
	}

	private static List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	@Test
	void theCatalogResponseExposesTheReadOnlyCapabilityFieldsAndTheRequestsDoNotAdvertiseThem() throws Exception {
		JsonNode admin = doc("admin");
		JsonNode response = admin.at("/components/schemas/GatewayResponse/properties");

		assertThat(names(response)).contains("capabilities", "capabilitiesSyncedAt");
		assertThat(response.at("/capabilitiesSyncedAt/description").asString()).containsIgnoringCase("adapter");
		for (String request : List.of("CreateGatewayRequest", "UpdateGatewayRequest")) {
			JsonNode props = admin.at("/components/schemas/" + request + "/properties");
			assertThat(names(props)).as(request).doesNotContain("capabilities", "capabilitiesSyncedAt");
		}
		assertThat(admin.at("/paths/~1api~1v1~1gateways/post/description").asString()).contains("capabilities")
				.containsIgnoringCase("read-only");
		assertThat(admin.at("/paths/~1api~1v1~1gateways~1{publicId}/patch/description").asString())
				.containsIgnoringCase("read-only");
	}

	@Test
	void theCapabilityDocumentListsEveryCapabilityAndItsParameterConventions() throws Exception {
		JsonNode admin = doc("admin");
		JsonNode view = admin.at("/components/schemas/GatewayCapabilitiesView");

		assertThat(names(view.get("properties"))).containsExactlyInAnyOrder("version", "supported", "currencies",
				"minAmount", "maxAmount");
		String text = view.toString();
		for (Capability capability : Capability.values()) {
			assertThat(text).as(capability.name()).contains(capability.name());
		}
		assertThat(text).contains("maxPerMinute").contains("linksPerMinute").contains("ttlHoursMin")
				.contains("cutoffLocalTime");
	}

	@Test
	void theTenantGatewaySchemasCarryTheRestrictionAndTheEffectiveSet() throws Exception {
		JsonNode admin = doc("admin");
		JsonNode response = admin.at("/components/schemas/TenantGatewayResponse/properties");

		assertThat(names(response)).contains("disabledCapabilities", "effectiveCapabilities");
		assertThat(response.at("/disabledCapabilities/description").asString()).containsIgnoringCase("restrict");
		for (String request : List.of("CreateTenantGatewayRequest", "ReplaceCredentialsRequest")) {
			JsonNode props = admin.at("/components/schemas/" + request + "/properties");
			assertThat(names(props)).as(request).contains("disabledCapabilities");
			assertThat(props.at("/disabledCapabilities/description").asString()).as(request)
					.contains("LINK_PAYMENT");
		}
		assertThat(admin.at("/components/schemas/ReplaceCredentialsRequest/required").toString())
				.doesNotContain("credentials");
	}

	@Test
	void theMerchantEndpointIsDocumentedInTheMerchantGroupOnly() throws Exception {
		JsonNode merchant = doc("merchant");
		JsonNode op = merchant.at(MERCHANT_GATEWAYS);

		assertThat(op.isMissingNode()).isFalse();
		assertThat(op.path("summary").asString()).isNotBlank();
		assertThat(op.path("tags").get(0).asString()).isEqualTo("Merchant gateways");
		assertThat(op.at("/security/0/ApiKeyAuth").isMissingNode()).isFalse();
		assertThat(op.path("description").asString()).contains("gateways:read").containsIgnoringCase("effective");
		for (String code : List.of("200", "401", "403", "503")) {
			assertThat(op.at("/responses/" + code).isMissingNode()).as(code).isFalse();
		}
		assertThat(op.at("/responses/200/content/*~1*/schema/$ref").asString()).endsWith("/MerchantGatewaysResponse");
		assertThat(doc("admin").at("/paths/~1api~1v1~1merchant~1gateways").isMissingNode()).isTrue();
		assertThat(doc("widget").at("/paths/~1api~1v1~1merchant~1gateways").isMissingNode()).isTrue();
	}

	@Test
	void theMerchantSchemasNeverDescribeCredentialsOrIds() throws Exception {
		JsonNode schemas = doc("merchant").at("/components/schemas");
		JsonNode item = schemas.get("MerchantGatewayResponse");

		assertThat(names(item.get("properties"))).containsExactlyInAnyOrder("code", "name", "effectiveCapabilities");
		assertThat(names(schemas.get("MerchantGatewaysResponse").get("properties"))).containsExactly("gateways");
		String text = schemas.toString();
		assertThat(text).doesNotContain("credentials").doesNotContain("disabledCapabilities");
		assertThat(doc("merchant").at("/paths/~1api~1v1~1merchant~1gateways").toString()).doesNotContain("apiKey");
	}

	@Test
	void theWidgetSessionViewDocumentsOnlySafeFeatureBooleans() throws Exception {
		JsonNode widget = doc("widget");
		JsonNode view = widget.at("/components/schemas/CheckoutSessionPublicView/properties");

		assertThat(names(view)).contains("features");
		JsonNode features = widget.at("/components/schemas/CheckoutFeatures");
		assertThat(names(features.get("properties"))).containsExactlyInAnyOrder("bankSelection", "linkPayment",
				"directCharge");
		for (String name : names(features.get("properties"))) {
			assertThat(features.at("/properties/" + name + "/type").asString()).as(name).isEqualTo("boolean");
			assertThat(features.at("/properties/" + name + "/description").asString()).as(name).isNotBlank();
		}
		assertThat(widget.toString()).doesNotContain("GatewayCapabilitiesView");
	}
}
