package com.kodicia.billing.gateways.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import com.kodicia.billing.gateways.usecase.CreateTenantGateway;
import com.kodicia.billing.gateways.usecase.DisableTenantGateway;
import com.kodicia.billing.gateways.usecase.EnableTenantGateway;
import com.kodicia.billing.gateways.usecase.GetTenantGateway;
import com.kodicia.billing.gateways.usecase.ListTenantGateways;
import com.kodicia.billing.gateways.service.NotificationUrls;
import com.kodicia.billing.gateways.usecase.ReplaceTenantGatewayCredentials;
import com.kodicia.billing.gateways.usecase.RotateNotificationKey;
import com.kodicia.billing.shared.GlobalExceptionHandler;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(TenantGatewayController.class)
@Import({ GlobalExceptionHandler.class, GatewaysExceptionHandler.class })
class InvalidCredentialsMappingTest {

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

	@Test
	void invalidGatewayCredentialsAre400WithoutEchoingThem() throws Exception {
		when(createTenantGateway.execute(any(), any(), any())).thenThrow(new InvalidGatewayCredentialsException("PAYPHONE"));
		mvc.perform(post("/api/v1/tenants/{t}/gateways", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"gatewayPublicId\":\"" + UUID.randomUUID() + "\",\"credentials\":{\"token\":\"SECRET-TOKEN\"}}"))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").exists())
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("SECRET-TOKEN"))));
	}
}
