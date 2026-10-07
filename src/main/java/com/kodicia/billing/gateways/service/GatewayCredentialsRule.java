package com.kodicia.billing.gateways.service;

import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import java.util.Map;

/**
 * Port a payment provider implements (as a Spring bean) to say what credentials its gateway needs. The
 * {@link GatewayCredentialsValidator} collects every rule by {@link #gatewayCode()} and applies the matching one when a
 * tenant enables the gateway or replaces its credentials; a gateway without a rule accepts any JSON object. Two rules
 * for the same code are a startup failure.
 */
public interface GatewayCredentialsRule {

	/** Catalog gateway code this rule applies to (compared case-insensitively). */
	String gatewayCode();

	/**
	 * @throws InvalidGatewayCredentialsException when the credentials lack what the gateway needs, with a FIXED detail
	 *         that never contains any credential value
	 */
	void validate(Map<String, Object> credentials);
}
