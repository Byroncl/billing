package com.kodicia.billing.gateways.service;

import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Gateway-specific checks of the credentials a tenant sends when enabling a gateway or replacing its credentials. The
 * checks come from the {@link GatewayCredentialsRule} beans that providers register; a gateway without a rule keeps
 * accepting any credentials. The offending values are never echoed in the error.
 */
@Component
public class GatewayCredentialsValidator {

	private final Map<String, GatewayCredentialsRule> rules = new HashMap<>();

	/** @throws IllegalStateException when two rules declare the same (case-insensitive) gateway code */
	public GatewayCredentialsValidator(List<GatewayCredentialsRule> rules) {
		for (GatewayCredentialsRule rule : rules) {
			String code = rule.gatewayCode().toUpperCase(Locale.ROOT);
			if (this.rules.putIfAbsent(code, rule) != null) {
				throw new IllegalStateException("Duplicate gateway credentials rule for code " + code);
			}
		}
	}

	/** @throws InvalidGatewayCredentialsException when the credentials lack what the gateway needs */
	public void validate(String gatewayCode, Map<String, Object> credentials) {
		GatewayCredentialsRule rule = gatewayCode == null ? null : rules.get(gatewayCode.toUpperCase(Locale.ROOT));
		if (rule != null) {
			rule.validate(credentials);
		}
	}
}
