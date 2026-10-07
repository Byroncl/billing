package com.kodicia.billing.gateways.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.InvalidDisabledCapabilitiesException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.GatewayCapabilitySource;
import com.kodicia.billing.gateways.service.GatewayCredentialsValidator;
import com.kodicia.billing.gateways.service.TenantGatewayService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/** Tenant restrictions are validated against what the ADAPTER supports, before anything is stored. */
@ExtendWith(MockitoExtension.class)
class TenantGatewayRestrictionUseCasesTest {

	static final UUID TENANT = UUID.randomUUID();
	static final Map<String, Object> CREDS = Map.of("apiKey", "k");
	static final GatewayCredentialsValidator NO_RULES = new GatewayCredentialsValidator(List.of());
	static final GatewayCapabilities SUPPORTED = GatewayCapabilities.builder().currencies("USD")
			.support(Capability.LINK_PAYMENT).support(Capability.BANK_CATALOG).build();

	@Mock
	TenantGatewayService service;

	Gateway gateway;
	GatewayCapabilitySource source;

	@BeforeEach
	void setUp() {
		gateway = Gateway.create("BANKY", "Banky", null);
		ReflectionTestUtils.setField(gateway, "id", 3L);
		source = code -> "BANKY".equals(code) ? Optional.of(SUPPORTED) : Optional.empty();
	}

	private CreateTenantGateway create() {
		return new CreateTenantGateway(service, NO_RULES, source);
	}

	private ReplaceTenantGatewayCredentials replace() {
		return new ReplaceTenantGatewayCredentials(service, NO_RULES, source);
	}

	private void stubCreate() {
		when(service.resolveTenantId(TENANT)).thenReturn(7L);
		when(service.findGatewayOrThrow(gateway.getPublicId())).thenReturn(gateway);
	}

	// ---- create ----

	@Test
	void createStoresTheValidatedRestrictions() {
		stubCreate();
		when(service.encrypt(CREDS)).thenReturn("ENC");
		when(service.save(any(TenantGateway.class))).thenAnswer(inv -> inv.getArgument(0));

		TenantGateway created = create().execute(TENANT, gateway.getPublicId(), CREDS, List.of("BANK_CATALOG"));

		assertThat(created.disabledCapabilities()).containsExactly(Capability.BANK_CATALOG);
	}

	@Test
	void createWithAnEmptyListStoresNoRestriction() {
		stubCreate();
		when(service.encrypt(CREDS)).thenReturn("ENC");
		when(service.save(any(TenantGateway.class))).thenAnswer(inv -> inv.getArgument(0));

		TenantGateway created = create().execute(TENANT, gateway.getPublicId(), CREDS, List.of());

		assertThat(created.disabledCapabilities()).isEmpty();
	}

	@Test
	void createRejectsAnUnknownNameWithAFixedDetailAndStoresNothing() {
		stubCreate();

		assertThatThrownBy(() -> create().execute(TENANT, gateway.getPublicId(), CREDS, List.of("TELEPORT_secret")))
				.isInstanceOf(InvalidDisabledCapabilitiesException.class)
				.hasMessageNotContaining("TELEPORT_secret").hasMessageContaining("LINK_PAYMENT");
		verify(service, never()).save(any());
	}

	@Test
	void createRejectsACapabilityTheAdapterDoesNotSupport() {
		stubCreate();

		assertThatThrownBy(() -> create().execute(TENANT, gateway.getPublicId(), CREDS, List.of("REVERSAL")))
				.isInstanceOf(InvalidDisabledCapabilitiesException.class)
				.hasMessageContaining("capabilities the gateway supports");
		verify(service, never()).save(any());
	}

	@Test
	void createRejectsRestrictionsForAGatewayWithoutAnAdapter() {
		source = code -> Optional.empty();
		stubCreate();

		assertThatThrownBy(() -> create().execute(TENANT, gateway.getPublicId(), CREDS, List.of("LINK_PAYMENT")))
				.isInstanceOf(InvalidDisabledCapabilitiesException.class).hasMessageContaining("no capability");
		verify(service, never()).save(any());
	}

	@Test
	void theTwoArgumentConstructorKnowsNoAdapterSoRestrictionsAreRejected() {
		stubCreate();

		assertThatThrownBy(() -> new CreateTenantGateway(service, NO_RULES).execute(TENANT, gateway.getPublicId(),
				CREDS, List.of("LINK_PAYMENT"))).isInstanceOf(InvalidDisabledCapabilitiesException.class);
	}

	// ---- patch ----

	private TenantGateway existing() {
		TenantGateway tg = TenantGateway.create(7L, gateway, "OLD");
		ReflectionTestUtils.setField(tg, "id", 99L);
		return tg;
	}

	@Test
	void patchCanChangeOnlyTheRestrictionsAndLeavesTheCredentialsAlone() {
		TenantGateway tg = existing();
		when(service.findOrThrow(TENANT, tg.getPublicId())).thenReturn(tg);
		when(service.save(tg)).thenReturn(tg);

		replace().execute(TENANT, tg.getPublicId(), null, List.of("LINK_PAYMENT"));

		assertThat(tg.disabledCapabilities()).containsExactly(Capability.LINK_PAYMENT);
		assertThat(tg.getCredentialsEncrypted()).isEqualTo("OLD");
		verify(service, never()).encrypt(any());
	}

	@Test
	void patchWithAnEmptyListClearsTheRestrictions() {
		TenantGateway tg = existing();
		tg.replaceDisabledCapabilities(java.util.Set.of(Capability.LINK_PAYMENT));
		when(service.findOrThrow(TENANT, tg.getPublicId())).thenReturn(tg);
		when(service.save(tg)).thenReturn(tg);

		replace().execute(TENANT, tg.getPublicId(), null, List.of());

		assertThat(tg.disabledCapabilities()).isEmpty();
	}

	@Test
	void patchWithBothReplacesCredentialsAndRestrictions() {
		TenantGateway tg = existing();
		when(service.findOrThrow(TENANT, tg.getPublicId())).thenReturn(tg);
		when(service.encrypt(CREDS)).thenReturn("NEW");
		when(service.save(tg)).thenReturn(tg);

		replace().execute(TENANT, tg.getPublicId(), CREDS, List.of("BANK_CATALOG"));

		assertThat(tg.getCredentialsEncrypted()).isEqualTo("NEW");
		assertThat(tg.disabledCapabilities()).containsExactly(Capability.BANK_CATALOG);
	}

	@Test
	void patchRejectsInvalidRestrictionsBeforeChangingAnything() {
		TenantGateway tg = existing();
		when(service.findOrThrow(TENANT, tg.getPublicId())).thenReturn(tg);

		assertThatThrownBy(() -> replace().execute(TENANT, tg.getPublicId(), CREDS, List.of("REVERSAL")))
				.isInstanceOf(InvalidDisabledCapabilitiesException.class);

		assertThat(tg.getCredentialsEncrypted()).isEqualTo("OLD");
		verify(service, never()).save(any());
	}

	@Test
	void aPatchWithNothingToChangeIsAProgrammingError() {
		assertThatThrownBy(() -> replace().execute(TENANT, UUID.randomUUID(), null, null))
				.isInstanceOf(IllegalArgumentException.class);
		verify(service, never()).save(any());
	}
}
