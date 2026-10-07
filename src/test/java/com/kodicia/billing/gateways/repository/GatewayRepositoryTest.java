package com.kodicia.billing.gateways.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.dto.GatewayFilter;
import com.kodicia.billing.gateways.dto.TenantGatewayFilter;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
public class GatewayRepositoryTest {

	@Autowired
	GatewayRepository gateways;
	@Autowired
	TenantGatewayRepository tenantGateways;
	@Autowired
	TenantRepository tenantRepository;
	@Autowired
	JdbcTemplate jdbc;

	Long tenantA;
	Long tenantB;

	@BeforeEach
	void tenants() {
		tenantA = tenantRepository.saveAndFlush(Tenant.create("A", "a", null, null, "a@t.com")).getId();
		tenantB = tenantRepository.saveAndFlush(Tenant.create("B", "b", null, null, "b@t.com")).getId();
	}

	@Test
	void catalogCodeIsUnique() {
		gateways.saveAndFlush(Gateway.create("STRIPE", "Stripe", null));

		assertThat(gateways.existsByCode("STRIPE")).isTrue();
		assertThat(gateways.existsByCodeAndPublicIdNot("STRIPE", java.util.UUID.randomUUID())).isTrue();
		assertThatThrownBy(() -> gateways.saveAndFlush(Gateway.create("STRIPE", "Other", null)))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void otherTenantsMayEnableTheSameGateway() {
		Gateway stripe = gateways.saveAndFlush(Gateway.create("STRIPE", "Stripe", null));
		tenantGateways.saveAndFlush(TenantGateway.create(tenantA, stripe, "ENC1"));

		assertThat(tenantGateways.existsByTenantIdAndGatewayId(tenantB, stripe.getId())).isFalse();
		tenantGateways.saveAndFlush(TenantGateway.create(tenantB, stripe, "ENC3"));
		assertThat(tenantGateways.existsByTenantIdAndGatewayId(tenantB, stripe.getId())).isTrue();
	}

	@Test
	void tenantAndGatewayPairIsUnique() {
		Gateway stripe = gateways.saveAndFlush(Gateway.create("STRIPE", "Stripe", null));
		tenantGateways.saveAndFlush(TenantGateway.create(tenantA, stripe, "ENC1"));

		assertThat(tenantGateways.existsByTenantIdAndGatewayId(tenantA, stripe.getId())).isTrue();
		assertThatThrownBy(() -> tenantGateways.saveAndFlush(TenantGateway.create(tenantA, stripe, "ENC2")))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void findByPublicIdIsScopedToTenant() {
		Gateway stripe = gateways.saveAndFlush(Gateway.create("STRIPE", "Stripe", null));
		TenantGateway tg = tenantGateways.saveAndFlush(TenantGateway.create(tenantA, stripe, "ENC"));

		assertThat(tenantGateways.findByPublicIdAndTenantId(tg.getPublicId(), tenantA)).isPresent();
		assertThat(tenantGateways.findByPublicIdAndTenantId(tg.getPublicId(), tenantB)).isEmpty();
	}

	@Test
	void catalogFilters() {
		Gateway stripe = Gateway.create("STRIPE", "Stripe Payments", null);
		Gateway paypal = Gateway.create("PAYPAL", "PayPal", null);
		paypal.deactivate();
		gateways.saveAndFlush(stripe);
		gateways.saveAndFlush(paypal);
		var page = PageRequest.of(0, 20);

		assertThat(gateways.findAll(GatewaySpecifications.from(new GatewayFilter(null, null, null)), page))
				.hasSize(2);
		assertThat(gateways.findAll(GatewaySpecifications.from(new GatewayFilter(true, null, null)), page))
				.extracting(Gateway::getCode).containsExactly("STRIPE");
		assertThat(gateways.findAll(GatewaySpecifications.from(new GatewayFilter(null, "pay", null)), page))
				.extracting(Gateway::getCode).containsExactly("PAYPAL");
		assertThat(gateways.findAll(GatewaySpecifications.from(new GatewayFilter(null, null, "payments")), page))
				.extracting(Gateway::getCode).containsExactly("STRIPE");
		assertThat(gateways.findAll(GatewaySpecifications.from(new GatewayFilter(null, "100%", null)), page))
				.isEmpty();
	}

	@Test
	void tenantGatewayFiltersAreTenantScoped() {
		Gateway stripe = gateways.saveAndFlush(Gateway.create("STRIPE", "Stripe", null));
		Gateway paypal = gateways.saveAndFlush(Gateway.create("PAYPAL", "PayPal", null));
		tenantGateways.saveAndFlush(TenantGateway.create(tenantA, stripe, "E1"));
		TenantGateway off = TenantGateway.create(tenantA, paypal, "E2");
		off.disable();
		tenantGateways.saveAndFlush(off);
		tenantGateways.saveAndFlush(TenantGateway.create(tenantB, stripe, "E3"));
		var page = PageRequest.of(0, 20);

		assertThat(tenantGateways.findAll(
				TenantGatewaySpecifications.from(tenantA, new TenantGatewayFilter(null, null)), page)).hasSize(2);
		assertThat(tenantGateways.findAll(
				TenantGatewaySpecifications.from(tenantA, new TenantGatewayFilter(true, null)), page))
				.extracting(t -> t.getGateway().getCode()).containsExactly("STRIPE");
		assertThat(tenantGateways.findAll(
				TenantGatewaySpecifications.from(tenantA, new TenantGatewayFilter(null, "payp")), page))
				.extracting(t -> t.getGateway().getCode()).containsExactly("PAYPAL");
	}

	@Test
	void noOpStateCallDoesNotBumpVersionOrUpdatedAtWhenNotSaved() {
		Gateway stripe = gateways.saveAndFlush(Gateway.create("STRIPE", "Stripe", null));
		TenantGateway tg = tenantGateways.saveAndFlush(TenantGateway.create(tenantA, stripe, "E1"));
		Long version = tg.getVersion();
		var updatedAt = tg.getUpdatedAt();

		if (tg.enable()) {
			tenantGateways.saveAndFlush(tg);
		}

		TenantGateway reloaded = tenantGateways.findById(tg.getId()).orElseThrow();
		assertThat(reloaded.getVersion()).isEqualTo(version);
		assertThat(reloaded.getUpdatedAt()).isEqualTo(updatedAt);
	}

	@Test
	void credentialsColumnHoldsOnlyWhatWasStored() {
		Gateway stripe = gateways.saveAndFlush(Gateway.create("STRIPE", "Stripe", null));
		TenantGateway tg = tenantGateways.saveAndFlush(TenantGateway.create(tenantA, stripe, "OPAQUE-BLOB"));

		String raw = jdbc.queryForObject("select credentials_encrypted from tenant_gateways where id = ?",
				String.class, tg.getId());
		assertThat(raw).isEqualTo("OPAQUE-BLOB");
	}
}
