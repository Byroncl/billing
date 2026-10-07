package com.kodicia.billing.gateways;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.gateways.domain.Gateway;
import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.repository.GatewayRepository;
import com.kodicia.billing.gateways.service.GatewayCredentialsValidator;
import com.kodicia.billing.gateways.usecase.CreateTenantGateway;
import com.kodicia.billing.gateways.usecase.ReplaceTenantGatewayCredentials;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/** Enabling or re-keying the PAYPHONE gateway requires a non-blank token and storeId; other gateways are untouched. */
@SpringBootTest
@Transactional
public class PayphoneCredentialsTest {

	@Autowired
	CreateTenantGateway create;
	@Autowired
	ReplaceTenantGatewayCredentials replace;
	@Autowired
	TenantRepository tenants;
	@Autowired
	GatewayRepository gateways;

	private static Map<String, Object> creds(Object token, Object storeId) {
		Map<String, Object> m = new HashMap<>();
		if (token != null) {
			m.put("token", token);
		}
		if (storeId != null) {
			m.put("storeId", storeId);
		}
		return m;
	}

	private Tenant tenant() {
		return tenants.saveAndFlush(
				Tenant.create("Acme", "acme-" + UUID.randomUUID(), null, null, UUID.randomUUID() + "@t.com"));
	}

	private Gateway payphone() {
		return gateways.findAll().stream().filter(g -> g.getCode().equals("PAYPHONE")).findFirst()
				.orElseGet(() -> gateways.saveAndFlush(Gateway.create("PAYPHONE", "Payphone", null)));
	}

	// ---- validator ----

	@Test
	void payphoneNeedsBothValuesNonBlank() {
		assertThatCode(() -> GatewayCredentialsValidator.validate("PAYPHONE", creds("t", "s"))).doesNotThrowAnyException();
		for (Map<String, Object> bad : java.util.List.<Map<String, Object>>of(creds(null, "s"), creds("t", null), creds("", "s"),
				creds("t", "  "), creds(12345, "s"), creds("t", 99), creds(null, null), Map.<String, Object>of("apiKey", "x"))) {
			assertThatThrownBy(() -> GatewayCredentialsValidator.validate("PAYPHONE", bad))
					.isInstanceOf(InvalidGatewayCredentialsException.class);
		}
	}

	@Test
	void theErrorNeverEchoesTheCredentials() {
		assertThatThrownBy(() -> GatewayCredentialsValidator.validate("PAYPHONE", creds("SECRET-TOKEN", " ")))
				.isInstanceOf(InvalidGatewayCredentialsException.class).hasMessageNotContaining("SECRET-TOKEN")
				.hasMessageContaining("token").hasMessageContaining("storeId");
	}

	@Test
	void otherGatewaysAreNotValidated() {
		assertThatCode(() -> GatewayCredentialsValidator.validate("STRIPE", Map.of("apiKey", "x")))
				.doesNotThrowAnyException();
		assertThatCode(() -> GatewayCredentialsValidator.validate("STRIPE", Map.of("token", ""))).doesNotThrowAnyException();
	}

	// ---- use cases ----

	@Test
	void enablingPayphoneWithoutAStoreIdIsRejectedAndNothingIsStored() {
		Tenant t = tenant();
		Gateway g = payphone();
		long before = count();
		assertThatThrownBy(() -> create.execute(t.getPublicId(), g.getPublicId(), creds("t", null)))
				.isInstanceOf(InvalidGatewayCredentialsException.class);
		assertThatThrownBy(() -> create.execute(t.getPublicId(), g.getPublicId(), creds(" ", "s")))
				.isInstanceOf(InvalidGatewayCredentialsException.class);
		assertThat(count()).isEqualTo(before);
	}

	@Test
	void enablingPayphoneWithBothValuesWorks() {
		Tenant t = tenant();
		TenantGateway tg = create.execute(t.getPublicId(), payphone().getPublicId(), creds("t", "s"));
		assertThat(tg.isEnabled()).isTrue();
	}

	@Test
	void replacingPayphoneCredentialsIsValidatedToo() {
		Tenant t = tenant();
		TenantGateway tg = create.execute(t.getPublicId(), payphone().getPublicId(), creds("t", "s"));
		assertThatThrownBy(() -> replace.execute(t.getPublicId(), tg.getPublicId(), creds("t2", "")))
				.isInstanceOf(InvalidGatewayCredentialsException.class);
		assertThatCode(() -> replace.execute(t.getPublicId(), tg.getPublicId(), creds("t2", "s2")))
				.doesNotThrowAnyException();
	}

	@Test
	void enablingAnotherGatewayStillAcceptsAnyCredentials() {
		Tenant t = tenant();
		Gateway other = gateways.saveAndFlush(Gateway.create("OTHER" + UUID.randomUUID().toString().substring(0, 8),
				"Other", null));
		assertThatCode(() -> create.execute(t.getPublicId(), other.getPublicId(), Map.of("whatever", "x")))
				.doesNotThrowAnyException();
	}

	private long count() {
		return gateways.count() >= 0 ? tenantGatewayCount() : 0;
	}

	@Autowired
	com.kodicia.billing.gateways.repository.TenantGatewayRepository tenantGateways;

	private long tenantGatewayCount() {
		return tenantGateways.count();
	}
}
