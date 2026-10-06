package com.kodicia.billing.configurations.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kodicia.billing.configurations.domain.InvalidLimitsException;
import com.kodicia.billing.configurations.domain.TenantLimits;
import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.service.TenantLimitsService;
import com.kodicia.billing.configurations.service.TenantSettingsService;
import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ConfigurationUseCasesTest {

	static final UUID TENANT = UUID.randomUUID();

	@Mock
	TenantSettingsService settingsService;
	@Mock
	TenantLimitsService limitsService;

	private static BigDecimal d(String v) {
		return new BigDecimal(v);
	}

	// ---- settings ----

	@Test
	void getSettingsReturnsEmptyWhenNoRowYet() {
		when(settingsService.find(TENANT)).thenReturn(Optional.empty());

		assertThat(new GetTenantSettings(settingsService).execute(TENANT)).isEmpty();
	}

	@Test
	void getSettingsPropagatesTenantNotFound() {
		when(settingsService.find(TENANT)).thenThrow(new TenantNotFoundException(TENANT));

		assertThatThrownBy(() -> new GetTenantSettings(settingsService).execute(TENANT))
				.isInstanceOf(TenantNotFoundException.class);
	}

	@Test
	void putSettingsCreatesRowLazilyOnFirstCall() {
		when(settingsService.resolveTenantId(TENANT)).thenReturn(7L);
		when(settingsService.find(TENANT)).thenReturn(Optional.empty());
		when(settingsService.save(any(TenantSettings.class))).thenAnswer(inv -> inv.getArgument(0));

		TenantSettings saved = new PutTenantSettings(settingsService).execute(TENANT, "https://hooks.test/x",
				"ops@test.com", null);

		assertThat(saved.getTenantId()).isEqualTo(7L);
		assertThat(saved.getWebhookUrl()).isEqualTo("https://hooks.test/x");
		assertThat(saved.getNotificationEmail()).isEqualTo("ops@test.com");
		assertThat(saved.getPublicId()).isNotNull();
	}

	@Test
	void putSettingsReplacesExistingRowAndNullClearsFields() {
		TenantSettings existing = TenantSettings.create(7L);
		existing.replace("https://hooks.test/x", "ops@test.com");
		when(settingsService.find(TENANT)).thenReturn(Optional.of(existing));
		when(settingsService.save(any(TenantSettings.class))).thenAnswer(inv -> inv.getArgument(0));

		TenantSettings saved = new PutTenantSettings(settingsService).execute(TENANT, null, "new@test.com", null);

		assertThat(saved).isSameAs(existing);
		assertThat(saved.getWebhookUrl()).isNull();
		assertThat(saved.getNotificationEmail()).isEqualTo("new@test.com");
	}

	@Test
	void putSettingsUnknownTenantSavesNothing() {
		when(settingsService.find(TENANT)).thenThrow(new TenantNotFoundException(TENANT));

		assertThatThrownBy(() -> new PutTenantSettings(settingsService).execute(TENANT, null, null, null))
				.isInstanceOf(TenantNotFoundException.class);
		verify(settingsService, never()).save(any());
	}

	@Test
	void putSettingsNormalizesAndStoresAllowedOrigins() {
		when(settingsService.resolveTenantId(TENANT)).thenReturn(7L);
		when(settingsService.find(TENANT)).thenReturn(Optional.empty());
		when(settingsService.save(any(TenantSettings.class))).thenAnswer(inv -> inv.getArgument(0));

		TenantSettings saved = new PutTenantSettings(settingsService).execute(TENANT, null, null,
				java.util.List.of("HTTPS://Shop.Example.com", "https://shop.example.com:443", "http://localhost:3000"));

		assertThat(saved.getAllowedOrigins()).containsExactly("http://localhost:3000", "https://shop.example.com");
	}

	@Test
	void putSettingsNullOrEmptyAllowedOriginsClearsThem() {
		TenantSettings existing = TenantSettings.create(7L);
		existing.replace(null, null, java.util.List.of("https://shop.example.com"));
		when(settingsService.find(TENANT)).thenReturn(Optional.of(existing));
		when(settingsService.save(any(TenantSettings.class))).thenAnswer(inv -> inv.getArgument(0));

		new PutTenantSettings(settingsService).execute(TENANT, null, null, java.util.List.of());
		assertThat(existing.getAllowedOrigins()).isEmpty();

		existing.replace(null, null, java.util.List.of("https://shop.example.com"));
		new PutTenantSettings(settingsService).execute(TENANT, null, null, null);
		assertThat(existing.getAllowedOrigins()).isEmpty();
	}

	@Test
	void putSettingsInvalidOriginSavesNothingAndKeepsStoredOnes() {
		TenantSettings existing = TenantSettings.create(7L);
		existing.replace(null, null, java.util.List.of("https://shop.example.com"));
		when(settingsService.find(TENANT)).thenReturn(Optional.of(existing));

		assertThatThrownBy(() -> new PutTenantSettings(settingsService).execute(TENANT, null, null,
				java.util.List.of("https://ok.example.com", "https://bad.example.com/path")))
				.isInstanceOf(com.kodicia.billing.configurations.domain.InvalidAllowedOriginException.class);
		verify(settingsService, never()).save(any());
		assertThat(existing.getAllowedOrigins()).containsExactly("https://shop.example.com");
	}

	// ---- limits ----

	@Test
	void getLimitsReturnsEmptyWhenNoRowYet() {
		when(limitsService.find(TENANT)).thenReturn(Optional.empty());

		assertThat(new GetTenantLimits(limitsService).execute(TENANT)).isEmpty();
	}

	@Test
	void putLimitsCreatesRowLazilyAndNormalizesScaleToTwoDecimals() {
		when(limitsService.resolveTenantId(TENANT)).thenReturn(7L);
		when(limitsService.find(TENANT)).thenReturn(Optional.empty());
		when(limitsService.save(any(TenantLimits.class))).thenAnswer(inv -> inv.getArgument(0));

		TenantLimits saved = new PutTenantLimits(limitsService).execute(TENANT, d("100"), 50, d("1000.5"));

		assertThat(saved.getTenantId()).isEqualTo(7L);
		assertThat(saved.getMaxTransactionAmount()).isEqualByComparingTo("100.00");
		assertThat(saved.getMaxTransactionAmount().scale()).isEqualTo(2);
		assertThat(saved.getMonthlyTransactionCountLimit()).isEqualTo(50);
		assertThat(saved.getMonthlyTransactionAmountLimit().scale()).isEqualTo(2);
	}

	@Test
	void putLimitsNullClearsEveryLimit() {
		TenantLimits existing = TenantLimits.create(7L);
		existing.replace(d("10.00"), 5, d("100.00"));
		when(limitsService.find(TENANT)).thenReturn(Optional.of(existing));
		when(limitsService.save(any(TenantLimits.class))).thenAnswer(inv -> inv.getArgument(0));

		TenantLimits saved = new PutTenantLimits(limitsService).execute(TENANT, null, null, null);

		assertThat(saved.getMaxTransactionAmount()).isNull();
		assertThat(saved.getMonthlyTransactionCountLimit()).isNull();
		assertThat(saved.getMonthlyTransactionAmountLimit()).isNull();
	}

	@Test
	void putLimitsRejectsMaxAboveMonthlyAmountAndSavesNothing() {
		when(limitsService.find(TENANT)).thenReturn(Optional.empty());
		when(limitsService.resolveTenantId(TENANT)).thenReturn(7L);

		assertThatThrownBy(() -> new PutTenantLimits(limitsService).execute(TENANT, d("100.01"), null, d("100.00")))
				.isInstanceOf(InvalidLimitsException.class);
		verify(limitsService, never()).save(any());
	}

	@Test
	void putLimitsAcceptsMaxEqualToMonthlyAmount() {
		when(limitsService.find(TENANT)).thenReturn(Optional.empty());
		when(limitsService.resolveTenantId(TENANT)).thenReturn(7L);
		when(limitsService.save(any(TenantLimits.class))).thenAnswer(inv -> inv.getArgument(0));

		TenantLimits saved = new PutTenantLimits(limitsService).execute(TENANT, d("100.00"), null, d("100.00"));

		assertThat(saved.getMaxTransactionAmount()).isEqualByComparingTo("100.00");
	}

	@Test
	void putLimitsRuleOnlyAppliesWhenBothAmountsAreSet() {
		TenantLimits limits = TenantLimits.create(7L);

		limits.replace(d("999999.00"), null, null);
		limits.replace(null, null, d("1.00"));

		assertThat(limits.getMonthlyTransactionAmountLimit()).isEqualByComparingTo("1.00");
	}

	@Test
	void failedCrossFieldRuleLeavesExistingValuesUntouched() {
		TenantLimits existing = TenantLimits.create(7L);
		existing.replace(d("10.00"), 5, d("100.00"));

		assertThatThrownBy(() -> existing.replace(d("500.00"), 9, d("100.00")))
				.isInstanceOf(InvalidLimitsException.class);

		assertThat(existing.getMaxTransactionAmount()).isEqualByComparingTo("10.00");
		assertThat(existing.getMonthlyTransactionCountLimit()).isEqualTo(5);
	}

	@Test
	void putLimitsUnknownTenantSavesNothing() {
		when(limitsService.find(TENANT)).thenThrow(new TenantNotFoundException(TENANT));

		assertThatThrownBy(() -> new PutTenantLimits(limitsService).execute(TENANT, null, null, null))
				.isInstanceOf(TenantNotFoundException.class);
		verify(limitsService, never()).save(any());
	}
}
