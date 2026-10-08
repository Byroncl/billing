package com.kodicia.billing.gateways.service;

import com.kodicia.billing.crypto.JdbcEncryptedColumn;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** {@code tenant_gateways.credentials_encrypted} (TEXT, optimistic {@code version}); written by {@link TenantGatewayService}. */
@Component
public class TenantGatewayCredentialsColumn extends JdbcEncryptedColumn {

	public TenantGatewayCredentialsColumn(JdbcTemplate jdbc) {
		super(jdbc, "tenant_gateways", "id", "credentials_encrypted", true, Set.of(TenantGatewayService.class));
	}
}
