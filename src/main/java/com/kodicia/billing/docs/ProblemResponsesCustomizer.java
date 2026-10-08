package com.kodicia.billing.docs;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springdoc.core.customizers.OpenApiCustomizer;

/**
 * Adds the shared RFC 7807 {@code ProblemDetail} schema and, per operation, only the error codes it can really
 * return (derived from the group, the HTTP method, the path and the presence of a body or query parameters).
 */
class ProblemResponsesCustomizer implements OpenApiCustomizer {

	private static final String PROBLEM_JSON = "application/problem+json";

	private final String group;

	ProblemResponsesCustomizer(String group) {
		this.group = group;
	}

	@Override
	public void customise(OpenAPI api) {
		if (api.getComponents() == null) {
			api.components(new Components());
		}
		api.getComponents().addSchemas("ProblemDetail", problemDetail());
		if (api.getPaths() == null) {
			return;
		}
		api.getPaths().forEach((path, item) -> item.readOperationsMap()
				.forEach((method, op) -> codes(path, method, op).forEach((code, text) -> add(op, code, text))));
	}

	private Map<String, String> codes(String path, PathItem.HttpMethod method, Operation op) {
		Map<String, String> codes = new LinkedHashMap<>();
		boolean write = method != PathItem.HttpMethod.GET;
		boolean hasInput = op.getRequestBody() != null || (op.getParameters() != null
				&& op.getParameters().stream().anyMatch(p -> "query".equals(p.getIn())));
		boolean byId = path.contains("{");
		switch (group) {
			case "merchant" -> {
				if (hasInput || byId) {
					codes.put("400", byId && !hasInput ? "Malformed id in the path." : "Invalid request.");
				}
				codes.put("401", "Missing, invalid or revoked API key.");
				codes.put("403", "The key lacks the required scope or the request IP is not allowed.");
				if (byId) {
					codes.put("404", "Not found for this tenant.");
				}
				if (hasIdempotencyKey(op)) {
					codes.put("400", "Invalid request or malformed Idempotency-Key header.");
				}
				if (write) {
					if (hasIdempotencyKey(op)) {
						codes.put("409", "No active gateway available for the tenant, or a request with the same "
								+ "Idempotency-Key from the same API key is still being processed (retry shortly).");
						codes.put("422", "A tenant limit was exceeded, or the same API key already used the "
								+ "Idempotency-Key with a different request body.");
					}
					else if (path.endsWith("/webhooks/redeliver")) {
						// Its own 409 comes from the controller; a redelivery has no tenant limit to exceed.
						codes.put("409", "The transaction cannot have its webhook delivered again right now.");
					}
					else {
						codes.put("409", "No active gateway available for the tenant.");
						codes.put("422", "A tenant limit was exceeded.");
					}
				}
			}
			case "widget" -> {
				codes.put("401", "Missing or invalid checkout token or public key (the two cases are indistinguishable).");
				codes.put("403", "The request origin is not allowed for this tenant.");
				codes.put("404", "Checkout session not found.");
				codes.put("410", "The checkout session expired or is already used.");
				if (write) {
					codes.put("409", "No active gateway available for the tenant.");
					codes.put("422", "A tenant limit was exceeded.");
					if (path.endsWith("/pay")) {
						codes.put("502", "The payment provider could not create the payment link; the transaction was failed. "
								+ "Retry with a new checkout session after `Retry-After` seconds.");
					}
				}
			}
			case "auth" -> {
				codes.put("400", "Invalid request: blank or oversized email or password.");
				codes.put("401", "Invalid credentials.");
			}
			// The provider notification endpoint answers its own documented JSON with HTTP 200 for every business outcome: no
			// authentication or lookup problem exists there, only the shared database outage 503 added below.
			case "webhooks" -> {
			}
			default -> {
				codes.put("401", "Missing, invalid or expired access token, or its user is no longer active.");
				codes.put("403", "The token is not a platform token.");
				if (hasInput || byId) {
					codes.put("400", byId && !hasInput ? "Malformed id in the path." : "Invalid request.");
				}
				if (byId || path.contains("{tenantPublicId}") || hasQueryParameter(op, "tenantPublicId")) {
					codes.put("404", "Resource not found.");
				}
				if (write) {
					codes.put("409", "The resource is in a state that does not allow this operation or already exists.");
				}
				if (path.endsWith("/reencrypt")) {
					codes.put("422", "Every stored secret is already under the active key: there is nothing to re-encrypt.");
				}
				if (path.endsWith("/notification-key")) {
					codes.put("422", "The gateway sends no notifications for this tenant (not supported by its adapter, or switched off).");
				}
			}
		}
		// Every operation sits behind the in-memory rate limiter (kodicia.ratelimit.*), which answers before any lookup.
		codes.put("429", "Too many requests. Please retry later. A rate limit was exceeded: the detail is the same fixed text "
				+ "for every limit and never names the caller. Wait `Retry-After` seconds before retrying.");
		// Every documented operation reads the database (auth filters included), so each can answer the outage 503.
		if ("widget".equals(group) && path.endsWith("/pay")) {
			codes.put("503", "The service is temporarily unavailable, or the payment provider is busy (its link queue is full): "
					+ "nothing was created and the checkout session stays open. Please retry the same session after `Retry-After` seconds.");
		}
		else {
			codes.put("503", "The service is temporarily unavailable. Please retry.");
		}
		return codes;
	}

	/** An optional tenant filter that 404s when the tenant does not exist (the admin cross-tenant reports). */
	private static boolean hasQueryParameter(Operation op, String name) {
		return op.getParameters() != null
				&& op.getParameters().stream().anyMatch(p -> "query".equals(p.getIn()) && name.equals(p.getName()));
	}

	private static boolean hasIdempotencyKey(Operation op) {
		return op.getParameters() != null && op.getParameters().stream()
				.anyMatch(p -> "header".equals(p.getIn()) && "Idempotency-Key".equals(p.getName()));
	}

	private void add(Operation op, String code, String description) {
		if (op.getResponses() == null) {
			op.setResponses(new ApiResponses());
		}
		if (op.getResponses().containsKey(code)) {
			return;
		}
		Schema<?> ref = new Schema<>().$ref("#/components/schemas/ProblemDetail");
		ApiResponse response = new ApiResponse().description(description)
				.content(new Content().addMediaType(PROBLEM_JSON, new MediaType().schema(ref)));
		if ("503".equals(code) || "502".equals(code)) {
			response.addHeaderObject("Retry-After", new Header()
					.description("Seconds to wait before retrying.")
					.schema(new IntegerSchema().example("502".equals(code) ? 10 : 5)));
		}
		else if ("429".equals(code)) {
			response.addHeaderObject("Retry-After", new Header()
					.description("Whole seconds to wait before retrying (at least 1, at most 3600).")
					.schema(new IntegerSchema().example(30)));
		}
		op.getResponses().addApiResponse(code, response);
	}

	private Schema<?> problemDetail() {
		ObjectSchema schema = new ObjectSchema();
		schema.description("RFC 7807 problem document.");
		schema.addProperty("type", new StringSchema().format("uri").example("about:blank"));
		schema.addProperty("title", new StringSchema().example("Not Found"));
		schema.addProperty("status", new IntegerSchema().example(404));
		schema.addProperty("detail", new StringSchema().example("Resource not found."));
		schema.addProperty("instance", new StringSchema().format("uri").example("/api/v1/merchant/transactions/..."));
		return schema;
	}
}
