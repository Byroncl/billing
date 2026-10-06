package com.kodicia.billing.auth;

import com.kodicia.billing.apikeys.domain.ApiKeyScope;

/** The authenticated API key lacks a scope required by the endpoint (HTTP 403). */
public class MissingScopeException extends RuntimeException {

	public MissingScopeException(ApiKeyScope scope) {
		super("The API key lacks the required scope: " + scope.value());
	}
}
