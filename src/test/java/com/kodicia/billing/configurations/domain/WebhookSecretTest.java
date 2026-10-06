package com.kodicia.billing.configurations.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.configurations.dto.WebhookSecretResponse;
import com.kodicia.billing.configurations.dto.TenantSettingsResponse;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WebhookSecretTest {

	@Test
	void aNewSettingsRowHasNoSecretAndReplaceNeverTouchesIt() {
		TenantSettings s = TenantSettings.create(1L);
		assertThat(s.isWebhookSecretConfigured()).isFalse();
		assertThat(s.getWebhookSecretEncrypted()).isNull();

		s.rotateWebhookSecret("ciphertext-1");
		assertThat(s.isWebhookSecretConfigured()).isTrue();
		s.replace("https://hooks.test/x", "a@b.com", null);
		s.replace(null, null);
		assertThat(s.getWebhookSecretEncrypted()).isEqualTo("ciphertext-1");

		s.rotateWebhookSecret("ciphertext-2");
		assertThat(s.getWebhookSecretEncrypted()).isEqualTo("ciphertext-2");
	}

	@Test
	void responsesNeverPrintTheSecret() {
		WebhookSecretResponse r = new WebhookSecretResponse("whsec_abcdef", Instant.now());
		assertThat(r.toString()).doesNotContain("whsec_abcdef");
	}

	@Test
	void settingsResponseExposesOnlyTheBooleanAndNeverTheCiphertext() {
		TenantSettings s = TenantSettings.create(1L);
		s.rotateWebhookSecret("ciphertext-xyz");
		TenantSettingsResponse r = TenantSettingsResponse.from(UUID.randomUUID(), Optional.of(s));
		assertThat(r.webhookSecretConfigured()).isTrue();
		assertThat(r.toString()).doesNotContain("ciphertext-xyz");
		assertThat(TenantSettingsResponse.from(UUID.randomUUID(), Optional.empty()).webhookSecretConfigured())
				.isFalse();
	}
}
