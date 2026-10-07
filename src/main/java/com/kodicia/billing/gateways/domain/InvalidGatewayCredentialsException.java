package com.kodicia.billing.gateways.domain;

/**
 * The credentials sent for a gateway do not have the shape that gateway needs. The detail is a fixed sentence supplied
 * by the gateway's credentials rule and never carries credential values.
 */
public class InvalidGatewayCredentialsException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public InvalidGatewayCredentialsException(String gatewayCode) {
		super("The credentials for gateway " + gatewayCode + " are not valid for that gateway");
	}

	/**
	 * @param requirement fixed text saying what the credentials must include, e.g. {@code "a non-blank text value for
	 *        'apiKey'"}; must never contain a credential value
	 */
	public InvalidGatewayCredentialsException(String gatewayCode, String requirement) {
		super("The credentials for gateway " + gatewayCode + " must include " + requirement);
	}
}
