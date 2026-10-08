package com.kodicia.billing.configurations.service;

import com.kodicia.billing.configurations.usecase.RotateWebhookSecret;
import com.kodicia.billing.crypto.JdbcEncryptedColumn;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** {@code tenant_settings.webhook_secret_encrypted} (VARCHAR 500, nullable, optimistic {@code version}); written by {@link RotateWebhookSecret}. */
@Component
public class WebhookSecretColumn extends JdbcEncryptedColumn {

	public WebhookSecretColumn(JdbcTemplate jdbc) {
		super(jdbc, "tenant_settings", "id", "webhook_secret_encrypted", true, Set.of(RotateWebhookSecret.class));
	}
}
