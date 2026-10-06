package com.kodicia.billing.configurations.usecase;

import com.kodicia.billing.configurations.domain.TenantSettings;
import com.kodicia.billing.configurations.service.TenantSettingsService;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Generates (or rotates) the tenant's webhook signing secret: 32 random bytes, stored AES-GCM encrypted through
 * the credentials cipher. The plaintext is returned to the caller once and never stored or logged.
 */
@Component
public class RotateWebhookSecret {

	static final String PREFIX = "whsec_";
	private static final int SECRET_BYTES = 32;

	/** The plaintext secret and when it was generated. */
	public record Generated(String secret, Instant createdAt) {

		@Override
		public String toString() {
			return "Generated[createdAt=" + createdAt + "]";
		}
	}

	private final TenantSettingsService service;
	private final CredentialsCipher cipher;
	private final Clock clock;
	private final SecureRandom random = new SecureRandom();

	public RotateWebhookSecret(TenantSettingsService service, CredentialsCipher cipher, Clock clock) {
		this.service = service;
		this.cipher = cipher;
		this.clock = clock;
	}

	@Transactional
	public Generated execute(UUID tenantPublicId) {
		TenantSettings settings = service.find(tenantPublicId)
				.orElseGet(() -> TenantSettings.create(service.resolveTenantId(tenantPublicId)));
		byte[] bytes = new byte[SECRET_BYTES];
		random.nextBytes(bytes);
		String secret = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		settings.rotateWebhookSecret(cipher.encrypt(secret));
		service.save(settings);
		return new Generated(secret, clock.instant());
	}
}
