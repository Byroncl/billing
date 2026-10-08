package com.kodicia.billing.observability;

import java.net.http.HttpTimeoutException;

/** The closed set of outcomes of a provider call (a bounded metric label). */
public final class ProviderOutcome {

	public static final String OK = "ok";
	public static final String HTTP_4XX = "http_4xx";
	public static final String HTTP_5XX = "http_5xx";
	public static final String TIMEOUT = "timeout";
	public static final String RATE_LIMITED = "rate_limited";
	/** Any other transport failure (connection refused, TLS, DNS). */
	public static final String ERROR = "error";

	private ProviderOutcome() {
	}

	public static String ofStatus(int httpStatus) {
		if (httpStatus >= 200 && httpStatus <= 299) {
			return OK;
		}
		if (httpStatus == 429) {
			return RATE_LIMITED;
		}
		return httpStatus >= 500 ? HTTP_5XX : HTTP_4XX;
	}

	public static String ofFailure(Throwable failure) {
		for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
			if (t instanceof HttpTimeoutException) {
				return TIMEOUT;
			}
		}
		return ERROR;
	}
}
