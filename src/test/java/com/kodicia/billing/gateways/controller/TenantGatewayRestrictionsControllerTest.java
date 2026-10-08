package com.kodicia.billing.gateways.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.InvalidDisabledCapabilitiesException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.usecase.CreateTenantGateway;
import com.kodicia.billing.gateways.usecase.DisableTenantGateway;
import com.kodicia.billing.gateways.usecase.EnableTenantGateway;
import com.kodicia.billing.gateways.usecase.GetTenantGateway;
import com.kodicia.billing.gateways.usecase.ListTenantGateways;
import com.kodicia.billing.gateways.service.NotificationUrls;
import com.kodicia.billing.gateways.usecase.ReplaceTenantGatewayCredentials;
import com.kodicia.billing.gateways.usecase.RotateNotificationKey;
import com.kodicia.billing.shared.GlobalExceptionHandler;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

/** Request routing and response shape of the tenant-gateway restrictions (`disabledCapabilities`). */
@WebMvcTest(TenantGatewayController.class)
@Import({ GlobalExceptionHandler.class, GatewaysExceptionHandler.class })
class TenantGatewayRestrictionsControllerTest {

	static final UUID TENANT = UUID.randomUUID();
	static final String BASE = "/api/v1/tenants/{tenant}/gateways";

	@Autowired
	MockMvc mvc;

	@MockitoBean
	CreateTenantGateway createTenantGateway;
	@MockitoBean
	GetTenantGateway getTenantGateway;
	@MockitoBean
	ListTenantGateways listTenantGateways;
	@MockitoBean
	ReplaceTenantGatewayCredentials replaceCredentials;
	@MockitoBean
	EnableTenantGateway enableTenantGateway;
	@MockitoBean
	DisableTenantGateway disableTenantGateway;
	@MockitoBean
	RotateNotificationKey rotateNotificationKey;
	@MockitoBean
	NotificationUrls notificationUrls;

	private static TenantGateway entry(Capability... disabled) {
		Gateway g = Gateway.create("BANKY", "Banky", null);
		g.replaceCapabilities(GatewayCapabilities.builder().currencies("USD").support(Capability.LINK_PAYMENT)
				.support(Capability.BANK_CATALOG).build(), Instant.parse("2026-01-01T00:00:00Z"));
		ReflectionTestUtils.setField(g, "id", 3L);
		TenantGateway tg = TenantGateway.create(7L, g, "ENCRYPTED-BLOB-XYZ");
		tg.replaceDisabledCapabilities(Set.of(disabled));
		return tg;
	}

	@Test
	void createWithRestrictionsPassesThemAndShowsBothViews() throws Exception {
		TenantGateway tg = entry(Capability.BANK_CATALOG);
		UUID gid = tg.getGateway().getPublicId();
		when(createTenantGateway.execute(eq(TENANT), eq(gid), eq(Map.of("apiKey", "k")), eq(List.of("BANK_CATALOG"))))
				.thenReturn(tg);

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content("{\"gatewayPublicId\":\"" + gid
				+ "\",\"credentials\":{\"apiKey\":\"k\"},\"disabledCapabilities\":[\"BANK_CATALOG\"]}"))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.disabledCapabilities[0]").value("BANK_CATALOG"))
				.andExpect(jsonPath("$.effectiveCapabilities.supported.LINK_PAYMENT").exists())
				.andExpect(jsonPath("$.effectiveCapabilities.supported.BANK_CATALOG").doesNotExist())
				.andExpect(jsonPath("$.effectiveCapabilities.version").value(1))
				.andExpect(jsonPath("$.effectiveCapabilities.currencies[0]").value("USD"));
	}

	@Test
	void anInvalidRestrictionIsA400WithTheFixedDetail() throws Exception {
		UUID gid = UUID.randomUUID();
		when(createTenantGateway.execute(any(), any(), any(), any()))
				.thenThrow(InvalidDisabledCapabilitiesException.unsupported());

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content("{\"gatewayPublicId\":\"" + gid
				+ "\",\"credentials\":{\"apiKey\":\"k\"},\"disabledCapabilities\":[\"REVERSAL\"]}"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail")
						.value("disabledCapabilities can only disable capabilities the gateway supports"));
	}

	@Test
	void patchWithOnlyRestrictionsCallsTheFourArgumentUseCaseWithoutCredentials() throws Exception {
		TenantGateway tg = entry(Capability.LINK_PAYMENT);
		when(replaceCredentials.execute(eq(TENANT), eq(tg.getPublicId()), eq(null), eq(List.of("LINK_PAYMENT"))))
				.thenReturn(tg);

		mvc.perform(patch(BASE + "/{id}", TENANT, tg.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"disabledCapabilities\":[\"LINK_PAYMENT\"]}")).andExpect(status().isOk())
				.andExpect(jsonPath("$.disabledCapabilities[0]").value("LINK_PAYMENT"));
	}

	@Test
	void patchWithAnEmptyListClearsTheRestrictions() throws Exception {
		TenantGateway tg = entry();
		when(replaceCredentials.execute(eq(TENANT), eq(tg.getPublicId()), eq(null), eq(List.of()))).thenReturn(tg);

		mvc.perform(patch(BASE + "/{id}", TENANT, tg.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"disabledCapabilities\":[]}")).andExpect(status().isOk())
				.andExpect(jsonPath("$.disabledCapabilities").isEmpty());
	}

	@Test
	void anEmptyPatchOrEmptyCredentialsOrAWrongTypeIsStillA400() throws Exception {
		UUID id = UUID.randomUUID();
		for (String body : new String[] { "{}", "{\"credentials\":{}}", "{\"disabledCapabilities\":\"LINK_PAYMENT\"}" }) {
			mvc.perform(patch(BASE + "/{id}", TENANT, id).contentType(MediaType.APPLICATION_JSON).content(body))
					.andExpect(status().isBadRequest());
		}
		verify(replaceCredentials, never()).execute(any(), any(), any(), any());
		verify(replaceCredentials, never()).execute(any(), any(), any());
	}

	@Test
	void theCredentialsOnlyPatchStillUsesTheThreeArgumentUseCase() throws Exception {
		TenantGateway tg = entry();
		when(replaceCredentials.execute(eq(TENANT), eq(tg.getPublicId()), eq(Map.of("apiKey", "new")))).thenReturn(tg);

		mvc.perform(patch(BASE + "/{id}", TENANT, tg.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"credentials\":{\"apiKey\":\"new\"}}")).andExpect(status().isOk());
	}
}
