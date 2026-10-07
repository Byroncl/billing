package com.kodicia.billing.transactions.payphone;

import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import com.kodicia.billing.gateways.service.GatewayCredentialsRule;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Payphone needs non-blank text values for {@code token} and {@code storeId}; the error never echoes them. */
@Component
public class PayphoneCredentialsRule implements GatewayCredentialsRule {

	private static final String REQUIREMENT = "non-blank text values for 'token' and 'storeId'";

	@Override
	public String gatewayCode() {
		return PayphoneGatewayAdapter.CODE;
	}

	@Override
	public void validate(Map<String, Object> credentials) {
		requireText(credentials, "token");
		requireText(credentials, "storeId");
	}

	private static void requireText(Map<String, Object> credentials, String key) {
		Object value = credentials == null ? null : credentials.get(key);
		if (!(value instanceof String text) || text.isBlank()) {
			throw new InvalidGatewayCredentialsException(PayphoneGatewayAdapter.CODE, REQUIREMENT);
		}
	}
}
