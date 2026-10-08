package com.kodicia.billing.gateways.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayAlreadyEnabledException;
import com.kodicia.billing.gateways.domain.GatewayInactiveException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.domain.TenantGatewayNotFoundException;
import com.kodicia.billing.gateways.dto.TenantGatewayFilter;
import com.kodicia.billing.gateways.usecase.CreateTenantGateway;
import com.kodicia.billing.gateways.usecase.DisableTenantGateway;
import com.kodicia.billing.gateways.usecase.EnableTenantGateway;
import com.kodicia.billing.gateways.usecase.GetTenantGateway;
import com.kodicia.billing.gateways.usecase.ListTenantGateways;
import com.kodicia.billing.gateways.service.NotificationUrls;
import com.kodicia.billing.gateways.usecase.ReplaceTenantGatewayCredentials;
import com.kodicia.billing.gateways.usecase.RotateNotificationKey;
import com.kodicia.billing.shared.GlobalExceptionHandler;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(TenantGatewayController.class)
@Import({ GlobalExceptionHandler.class, GatewaysExceptionHandler.class })
class TenantGatewayControllerTest {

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

	private static TenantGateway entry() {
		Gateway g = Gateway.create("STRIPE", "Stripe", null);
		ReflectionTestUtils.setField(g, "id", 3L);
		TenantGateway tg = TenantGateway.create(7L, g, "ENCRYPTED-BLOB-XYZ");
		ReflectionTestUtils.setField(tg, "id", 99L);
		ReflectionTestUtils.setField(tg, "version", 4L);
		return tg;
	}

	private static String body(UUID gatewayId) {
		return "{\"gatewayPublicId\":\"" + gatewayId + "\",\"credentials\":{\"apiKey\":\"sk_live_SUPERSECRET\"}}";
	}

	@Test
	void createReturns201AndNeverLeaksCredentialsOrNumericIds() throws Exception {
		TenantGateway tg = entry();
		UUID gid = tg.getGateway().getPublicId();
		when(createTenantGateway.execute(eq(TENANT), eq(gid), eq(Map.of("apiKey", "sk_live_SUPERSECRET"))))
				.thenReturn(tg);

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(body(gid)))
				.andExpect(status().isCreated())
				.andExpect(header().string("Location",
						"/api/v1/tenants/" + TENANT + "/gateways/" + tg.getPublicId()))
				.andExpect(jsonPath("$.publicId").value(tg.getPublicId().toString()))
				.andExpect(jsonPath("$.tenantPublicId").value(TENANT.toString()))
				.andExpect(jsonPath("$.gateway.publicId").value(gid.toString()))
				.andExpect(jsonPath("$.gateway.code").value("STRIPE"))
				.andExpect(jsonPath("$.gateway.name").value("Stripe"))
				.andExpect(jsonPath("$.enabled").value(true))
				.andExpect(jsonPath("$.version").value(4))
				.andExpect(jsonPath("$.credentials").doesNotExist())
				.andExpect(jsonPath("$.credentialsEncrypted").doesNotExist())
				.andExpect(jsonPath("$.id").doesNotExist())
				.andExpect(jsonPath("$.tenantId").doesNotExist())
				.andExpect(jsonPath("$.gateway.id").doesNotExist())
				.andExpect(content().string(not(containsString("SUPERSECRET"))))
				.andExpect(content().string(not(containsString("ENCRYPTED-BLOB"))));
	}

	@Test
	void createValidatesInput() throws Exception {
		UUID gid = UUID.randomUUID();
		String[] bad = { "{\"credentials\":{\"a\":\"b\"}}", "{\"gatewayPublicId\":\"" + gid + "\"}",
				"{\"gatewayPublicId\":\"" + gid + "\",\"credentials\":{}}",
				"{\"gatewayPublicId\":\"" + gid + "\",\"credentials\":\"plain\"}",
				"{\"gatewayPublicId\":\"nope\",\"credentials\":{\"a\":\"b\"}}" };
		for (String b : bad) {
			mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(b))
					.andExpect(status().isBadRequest());
		}
		verify(createTenantGateway, never()).execute(any(), any(), any());
	}

	@Test
	void validationErrorsDoNotEchoCredentials() throws Exception {
		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON)
				.content("{\"credentials\":{\"apiKey\":\"sk_live_SUPERSECRET\"}}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().string(not(containsString("SUPERSECRET"))));
	}

	@Test
	void createConflictsAndNotFounds() throws Exception {
		UUID gid = UUID.randomUUID();
		when(createTenantGateway.execute(any(), any(), any()))
				.thenThrow(new GatewayAlreadyEnabledException("STRIPE"))
				.thenThrow(new GatewayInactiveException("STRIPE"))
				.thenThrow(new TenantNotFoundException(TENANT));

		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(body(gid)))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.status").value(409));
		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(body(gid)))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.status").value(409));
		mvc.perform(post(BASE, TENANT).contentType(MediaType.APPLICATION_JSON).content(body(gid)))
				.andExpect(status().isNotFound());
	}

	@Test
	void getReturnsEntryAndUnknownIs404() throws Exception {
		TenantGateway tg = entry();
		UUID missing = UUID.randomUUID();
		when(getTenantGateway.execute(TENANT, tg.getPublicId())).thenReturn(tg);
		when(getTenantGateway.execute(TENANT, missing)).thenThrow(new TenantGatewayNotFoundException(missing));

		mvc.perform(get(BASE + "/{id}", TENANT, tg.getPublicId())).andExpect(status().isOk())
				.andExpect(jsonPath("$.credentials").doesNotExist())
				.andExpect(content().string(not(containsString("ENCRYPTED-BLOB"))));
		mvc.perform(get(BASE + "/{id}", TENANT, missing)).andExpect(status().isNotFound());
	}

	@Test
	void listReturnsEnvelopeAndPassesFilters() throws Exception {
		Page<TenantGateway> page = new PageImpl<>(List.of(entry()), PageRequest.of(0, 20), 1);
		when(listTenantGateways.execute(eq(TENANT), any(TenantGatewayFilter.class), any(Pageable.class)))
				.thenReturn(page);

		mvc.perform(get(BASE, TENANT).param("enabled", "true").param("gatewayCode", "STR"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.content.length()").value(1))
				.andExpect(jsonPath("$.content[0].tenantPublicId").value(TENANT.toString()))
				.andExpect(jsonPath("$.content[0].credentials").doesNotExist())
				.andExpect(jsonPath("$.totalElements").value(1));

		ArgumentCaptor<TenantGatewayFilter> filter = ArgumentCaptor.forClass(TenantGatewayFilter.class);
		verify(listTenantGateways).execute(eq(TENANT), filter.capture(), any(Pageable.class));
		assertThat(filter.getValue()).isEqualTo(new TenantGatewayFilter(true, "STR"));
		mvc.perform(get(BASE, TENANT).param("size", "0")).andExpect(status().isBadRequest());
		mvc.perform(get(BASE, TENANT).param("sort", "credentialsEncrypted")).andExpect(status().isBadRequest());
	}

	@Test
	void patchReplacesCredentialsWithoutEchoingThem() throws Exception {
		TenantGateway tg = entry();
		when(replaceCredentials.execute(eq(TENANT), eq(tg.getPublicId()), eq(Map.of("apiKey", "new"))))
				.thenReturn(tg);

		mvc.perform(patch(BASE + "/{id}", TENANT, tg.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"credentials\":{\"apiKey\":\"new\"}}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.credentials").doesNotExist())
				.andExpect(content().string(not(containsString("\"new\""))));
		mvc.perform(patch(BASE + "/{id}", TENANT, tg.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"credentials\":{}}")).andExpect(status().isBadRequest());
		mvc.perform(patch(BASE + "/{id}", TENANT, tg.getPublicId()).contentType(MediaType.APPLICATION_JSON)
				.content("{}")).andExpect(status().isBadRequest());
	}

	@Test
	void enableAndDisableReturnEntry() throws Exception {
		TenantGateway tg = entry();
		when(enableTenantGateway.execute(TENANT, tg.getPublicId())).thenReturn(tg);
		when(disableTenantGateway.execute(TENANT, tg.getPublicId())).thenReturn(tg);

		mvc.perform(post(BASE + "/{id}/enable", TENANT, tg.getPublicId())).andExpect(status().isOk());
		mvc.perform(post(BASE + "/{id}/disable", TENANT, tg.getPublicId())).andExpect(status().isOk());
	}

	@Test
	void enableOfInactiveCatalogGatewayReturns409() throws Exception {
		when(enableTenantGateway.execute(any(), any())).thenThrow(new GatewayInactiveException("STRIPE"));

		mvc.perform(post(BASE + "/{id}/enable", TENANT, UUID.randomUUID())).andExpect(status().isConflict());
	}

	@Test
	void deleteIsNotAllowed() throws Exception {
		mvc.perform(delete(BASE + "/{id}", TENANT, UUID.randomUUID())).andExpect(status().isMethodNotAllowed());
		mvc.perform(delete(BASE, TENANT)).andExpect(status().isMethodNotAllowed());
	}
}
