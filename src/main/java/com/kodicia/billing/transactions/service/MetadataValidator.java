package com.kodicia.billing.transactions.service;

import com.kodicia.billing.transactions.domain.InvalidMetadataException;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Enforces the 4 KB serialized-size limit on tenant metadata (shape is enforced by the request type). */
@Component
public class MetadataValidator {

	public static final int MAX_BYTES = 4096;

	private final JsonMapper mapper = JsonMapper.builder().build();

	/** @throws InvalidMetadataException when the serialized form exceeds {@link #MAX_BYTES} bytes */
	public void validate(Map<String, Object> metadata) {
		if (metadata == null) {
			return;
		}
		try {
			if (mapper.writeValueAsBytes(metadata).length > MAX_BYTES) {
				throw new InvalidMetadataException("metadata must not exceed " + MAX_BYTES + " bytes");
			}
		} catch (JacksonException e) {
			throw new InvalidMetadataException("metadata must be a JSON object");
		}
	}
}
