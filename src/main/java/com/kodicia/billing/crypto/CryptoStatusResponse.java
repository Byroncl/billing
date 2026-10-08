package com.kodicia.billing.crypto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * The key rotation status the operator watches: configured key ids (ids only, never key material), the active id, the exact
 * number of stored values per key id in every encrypted column, which keys may be retired and the last run.
 */
@Schema(description = "Key rotation status: key ids (never key material), the active key id, the exact count of stored secrets "
		+ "per key id in every encrypted column, the key ids that may be removed from the configuration and the last run.")
public record CryptoStatusResponse(
		@Schema(description = "Ids of the configured keys, in configuration order (k0 first when present). Ids only.", example = "[\"k0\", \"k1\"]") List<String> keyIds,
		@Schema(description = "The key id every NEW secret is encrypted under.", example = "k1") String activeKeyId,
		@Schema(description = "One entry per encrypted column with the exact number of stored values per key id.") List<Column> columns,
		@Schema(description = "Key ids other than the active one that no stored value uses in ANY column: they can be removed from "
				+ "the configuration. A key is never listed while a legacy (unprefixed) value exists and the key is k0.", example = "[\"k0\"]") List<String> retirableKeyIds,
		@Schema(description = "The most recent re-encryption run (running or finished), or null when none was ever started.", nullable = true) RotationRunResponse lastRun) {

	/** Counts per key id of one encrypted column. */
	@Schema(name = "CryptoColumnStatus", description = "How many stored secrets of one encrypted column are under each key id.")
	public record Column(
			@Schema(description = "The encrypted column as table.column.", example = "tenant_gateways.credentials_encrypted") String name,
			@Schema(description = "Rows per configured key id, plus `legacy` (written before key rotation existed, read with k0) "
					+ "and `unknown` (a key id that is not configured, or a malformed value). NULL values are not counted.",
					example = "{\"k0\": 2, \"k1\": 40, \"legacy\": 0, \"unknown\": 0}") java.util.Map<String, Long> counts) {
	}
}
