package com.kodicia.billing.shared;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/**
 * Answers a connection-class failure thrown while handling a request with the fixed 503 problem ({@link
 * DatabaseFailures}). It is a resolver (registered FIRST, see {@link DatabaseUnavailableConfig}) and not an
 * {@code @ExceptionHandler}, because the decision depends on the whole cause chain: a handler method cannot decline an
 * exception it matched (a {@code JpaSystemException} is only an outage when a connection failure is inside it), while a
 * resolver that returns {@code null} leaves every other exception to the existing advices, so all other mappings and
 * the lock-timeout 503 are untouched. One resolver covers every module, including the transactions endpoints.
 */
final class DatabaseUnavailableResolver implements HandlerExceptionResolver {

	@Override
	public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler,
			Exception ex) {
		if (!DatabaseFailures.isConnectionFailure(ex) || response.isCommitted()) {
			return null;
		}
		DatabaseFailures.report("http", ex);
		try {
			response.reset();
			DatabaseFailures.writeUnavailable(request, response);
		}
		catch (IOException | IllegalStateException e) {
			return null;
		}
		return new ModelAndView();
	}
}
