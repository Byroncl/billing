package com.kodicia.billing.configurations.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.configurations.domain.TenantLimits;
import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.dao.DataIntegrityViolationException;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ConfigurationRepositoryTest {

	@Autowired
	TenantSettingsRepository settingsRepository;
	@Autowired
	TenantLimitsRepository limitsRepository;
	@Autowired
	TenantRepository tenantRepository;

	Long tenantA;
	Long tenantB;

	@BeforeEach
	void tenants() {
		tenantA = tenantRepository.saveAndFlush(Tenant.create("A", "a", null, null, "a@t.com")).getId();
		tenantB = tenantRepository.saveAndFlush(Tenant.create("B", "b", null, null, "b@t.com")).getId();
	}

	@Test
	void settingsRoundTripAndLookupByTenant() {
		TenantSettings s = TenantSettings.create(tenantA);
		s.replace("https://hooks.test/a", "ops@a.com");
		settingsRepository.saveAndFlush(s);

		TenantSettings found = settingsRepository.findByTenantId(tenantA).orElseThrow();
		assertThat(found.getWebhookUrl()).isEqualTo("https://hooks.test/a");
		assertThat(found.getNotificationEmail()).isEqualTo("ops@a.com");
		assertThat(found.getVersion()).isZero();
		assertThat(found.getCreatedAt()).isNotNull();
		assertThat(settingsRepository.findByTenantId(tenantB)).isEmpty();
	}

	@Test
	void settingsUpdateBumpsVersion() {
		TenantSettings s = settingsRepository.saveAndFlush(TenantSettings.create(tenantA));
		s.replace("https://hooks.test/new", null);
		settingsRepository.saveAndFlush(s);

		assertThat(settingsRepository.findByTenantId(tenantA).orElseThrow().getVersion()).isEqualTo(1L);
	}

	@Test
	void settingsAllowOnlyOneRowPerTenant() {
		settingsRepository.saveAndFlush(TenantSettings.create(tenantA));

		assertThatThrownBy(() -> settingsRepository.saveAndFlush(TenantSettings.create(tenantA)))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void settingsRequireAnExistingTenant() {
		assertThatThrownBy(() -> settingsRepository.saveAndFlush(TenantSettings.create(987654L)))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void limitsRoundTripKeepsScaleAndNulls() {
		TenantLimits l = TenantLimits.create(tenantA);
		l.replace(new BigDecimal("250.50"), 100, new BigDecimal("10000.00"));
		limitsRepository.saveAndFlush(l);

		TenantLimits found = limitsRepository.findByTenantId(tenantA).orElseThrow();
		assertThat(found.getMaxTransactionAmount()).isEqualByComparingTo("250.50");
		assertThat(found.getMonthlyTransactionCountLimit()).isEqualTo(100);
		assertThat(found.getMonthlyTransactionAmountLimit()).isEqualByComparingTo("10000.00");

		found.replace(null, null, null);
		limitsRepository.saveAndFlush(found);
		TenantLimits cleared = limitsRepository.findByTenantId(tenantA).orElseThrow();
		assertThat(cleared.getMaxTransactionAmount()).isNull();
		assertThat(cleared.getMonthlyTransactionCountLimit()).isNull();
		assertThat(cleared.getMonthlyTransactionAmountLimit()).isNull();
		assertThat(cleared.getVersion()).isEqualTo(1L);
		assertThat(limitsRepository.findByTenantId(tenantB)).isEmpty();
	}

	@Test
	void limitsAllowOnlyOneRowPerTenant() {
		limitsRepository.saveAndFlush(TenantLimits.create(tenantA));

		assertThatThrownBy(() -> limitsRepository.saveAndFlush(TenantLimits.create(tenantA)))
				.isInstanceOf(DataIntegrityViolationException.class);
	}
}
