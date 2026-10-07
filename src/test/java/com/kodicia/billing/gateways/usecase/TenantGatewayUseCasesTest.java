package com.kodicia.billing.gateways.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayAlreadyEnabledException;
import com.kodicia.billing.gateways.domain.GatewayInactiveException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.GatewayCredentialsValidator;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class TenantGatewayUseCasesTest {

	static final UUID TENANT = UUID.randomUUID();
	static final Map<String, Object> CREDS = Map.of("apiKey", "k");
	static final GatewayCredentialsValidator NO_RULES = new GatewayCredentialsValidator(java.util.List.of());

	@Mock
	TenantGatewayService service;

	private static Gateway gateway(boolean active) {
		Gateway g = Gateway.create("STRIPE", "Stripe", null);
		if (!active) {
			g.deactivate();
		}
		ReflectionTestUtils.setField(g, "id", 3L);
		return g;
	}

	@Test
	void createEncryptsCredentialsAndPersistsEnabledEntryInResolvedTenant() {
		Gateway g = gateway(true);
		when(service.resolveTenantId(TENANT)).thenReturn(7L);
		when(service.findGatewayOrThrow(g.getPublicId())).thenReturn(g);
		when(service.encrypt(CREDS)).thenReturn("ENC");
		when(service.save(any(TenantGateway.class))).thenAnswer(inv -> inv.getArgument(0));

		TenantGateway created = new CreateTenantGateway(service, NO_RULES).execute(TENANT, g.getPublicId(), CREDS);

		verify(service).assertNotEnabled(7L, g);
		assertThat(created.getTenantId()).isEqualTo(7L);
		assertThat(created.getGateway()).isSameAs(g);
		assertThat(created.getCredentialsEncrypted()).isEqualTo("ENC");
		assertThat(created.isEnabled()).isTrue();
	}

	@Test
	void createRejectsInactiveCatalogGateway() {
		Gateway g = gateway(false);
		when(service.resolveTenantId(TENANT)).thenReturn(7L);
		when(service.findGatewayOrThrow(g.getPublicId())).thenReturn(g);

		assertThatThrownBy(() -> new CreateTenantGateway(service, NO_RULES).execute(TENANT, g.getPublicId(), CREDS))
				.isInstanceOf(GatewayInactiveException.class);
		verify(service, never()).save(any());
	}

	@Test
	void createRejectsAlreadyEnabledPair() {
		Gateway g = gateway(true);
		when(service.resolveTenantId(TENANT)).thenReturn(7L);
		when(service.findGatewayOrThrow(g.getPublicId())).thenReturn(g);
		doThrow(new GatewayAlreadyEnabledException("STRIPE")).when(service).assertNotEnabled(7L, g);

		assertThatThrownBy(() -> new CreateTenantGateway(service, NO_RULES).execute(TENANT, g.getPublicId(), CREDS))
				.isInstanceOf(GatewayAlreadyEnabledException.class);
		verify(service, never()).save(any());
	}

	@Test
	void createFailsWhenTenantUnknown() {
		when(service.resolveTenantId(TENANT)).thenThrow(new TenantNotFoundException(TENANT));

		assertThatThrownBy(() -> new CreateTenantGateway(service, NO_RULES).execute(TENANT, UUID.randomUUID(), CREDS))
				.isInstanceOf(TenantNotFoundException.class);
	}

	@Test
	void replaceCredentialsReEncryptsAndSaves() {
		TenantGateway tg = TenantGateway.create(7L, gateway(true), "OLD");
		when(service.findOrThrow(TENANT, tg.getPublicId())).thenReturn(tg);
		when(service.encrypt(CREDS)).thenReturn("NEW");
		when(service.save(tg)).thenReturn(tg);

		new ReplaceTenantGatewayCredentials(service, NO_RULES).execute(TENANT, tg.getPublicId(), CREDS);

		assertThat(tg.getCredentialsEncrypted()).isEqualTo("NEW");
	}

	@Test
	void disableAndEnableAreNoOpsWhenAlreadyInState() {
		TenantGateway tg = TenantGateway.create(7L, gateway(true), "ENC");
		Instant before = tg.getUpdatedAt();
		when(service.findOrThrow(TENANT, tg.getPublicId())).thenReturn(tg);

		new EnableTenantGateway(service).execute(TENANT, tg.getPublicId());

		verify(service, never()).save(any());
		assertThat(tg.getUpdatedAt()).isEqualTo(before);

		new DisableTenantGateway(service).execute(TENANT, tg.getPublicId());
		assertThat(tg.isEnabled()).isFalse();
		verify(service).save(tg);
	}

	@Test
	void reEnablingWhenCatalogGatewayIsInactiveIsRejected() {
		Gateway g = gateway(true);
		TenantGateway tg = TenantGateway.create(7L, g, "ENC");
		tg.disable();
		g.deactivate();
		when(service.findOrThrow(TENANT, tg.getPublicId())).thenReturn(tg);

		assertThatThrownBy(() -> new EnableTenantGateway(service).execute(TENANT, tg.getPublicId()))
				.isInstanceOf(GatewayInactiveException.class);
		assertThat(tg.isEnabled()).isFalse();
		verify(service, never()).save(any());
	}
}
