package com.kodicia.billing.gateways.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.GatewayNotFoundException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.domain.TenantGatewayNotFoundException;
import com.kodicia.billing.gateways.repository.GatewayRepository;
import com.kodicia.billing.gateways.repository.TenantGatewayRepository;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.tenants.service.TenantService;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** Real DB + real cipher: proves credentials are encrypted at rest and decrypt back. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ TenantGatewayService.class, GatewayService.class, TenantService.class, CredentialsCipher.class })
class TenantGatewayServiceTest {

	@Autowired
	TenantGatewayService service;
	@Autowired
	GatewayRepository gateways;
	@Autowired
	TenantGatewayRepository tenantGateways;
	@Autowired
	TenantRepository tenantRepository;
	@Autowired
	JdbcTemplate jdbc;

	private static final Map<String, Object> CREDS = Map.of("apiKey", "sk_live_SUPERSECRET", "mode", "live");

	@Test
	void storesCredentialsEncryptedNotPlaintextAndDecryptsRoundTrip() {
		Tenant tenant = tenantRepository.saveAndFlush(Tenant.create("A", "a", null, null, "a@t.com"));
		Gateway stripe = gateways.saveAndFlush(Gateway.create("STRIPE", "Stripe", null));

		String encrypted = service.encrypt(CREDS);
		TenantGateway saved = service.save(TenantGateway.create(tenant.getId(), stripe, encrypted));
		tenantGateways.flush();

		String raw = jdbc.queryForObject("select credentials_encrypted from tenant_gateways where id = ?",
				String.class, saved.getId());
		assertThat(raw).isNotBlank().doesNotContain("SUPERSECRET").doesNotContain("apiKey").doesNotContain("sk_live");
		assertThat(service.decryptCredentials(saved)).isEqualTo(CREDS);
	}

	@Test
	void encryptingTwiceProducesDifferentStoredValues() {
		assertThat(service.encrypt(CREDS)).isNotEqualTo(service.encrypt(CREDS));
	}

	@Test
	void findOrThrowIsTenantScopedAndReportsNotFound() {
		Tenant a = tenantRepository.saveAndFlush(Tenant.create("A", "a", null, null, "a@t.com"));
		Tenant b = tenantRepository.saveAndFlush(Tenant.create("B", "b", null, null, "b@t.com"));
		Gateway stripe = gateways.saveAndFlush(Gateway.create("STRIPE", "Stripe", null));
		TenantGateway tg = service.save(TenantGateway.create(a.getId(), stripe, service.encrypt(CREDS)));

		assertThat(service.findOrThrow(a.getPublicId(), tg.getPublicId()).getId()).isEqualTo(tg.getId());
		assertThatThrownBy(() -> service.findOrThrow(b.getPublicId(), tg.getPublicId()))
				.isInstanceOf(TenantGatewayNotFoundException.class);
	}

	@Test
	void findGatewayThrowsWhenUnknown() {
		assertThatThrownBy(() -> service.findGatewayOrThrow(UUID.randomUUID()))
				.isInstanceOf(GatewayNotFoundException.class);
	}
}
