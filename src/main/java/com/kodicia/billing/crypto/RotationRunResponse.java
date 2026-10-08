package com.kodicia.billing.crypto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A re-encryption run as the operator sees it: states and counts only, no internal ids, never any secret. */
@Schema(description = "A re-encryption run: its state and, per encrypted column, how many secrets were re-encrypted and how many "
		+ "failed per code. Counts and states only.")
public record RotationRunResponse(
		@Schema(description = "Public id of the run.", example = "0b6f4b1e-8c1e-4c0a-9f5e-2f7a1c9d3e11") UUID runId,
		@Schema(description = "RUNNING, COMPLETED, CANCELED or FAILED.", example = "RUNNING") String status,
		@Schema(description = "True when the run only counts and verifies and writes nothing to the encrypted columns.", example = "false") boolean dryRun,
		@Schema(description = "The key id the run re-encrypts to.", example = "k1") String activeKeyId,
		@Schema(description = "Rows per batch.", example = "200") int batchSize,
		@Schema(description = "True once cancel was requested: the run stops after the current batch.", example = "false") boolean cancelRequested,
		@Schema(description = "When the run started.", example = "2026-03-01T10:00:00Z") Instant startedAt,
		@Schema(description = "When the run ended; null while it is RUNNING.", example = "2026-03-01T10:04:12Z", nullable = true) Instant finishedAt,
		@Schema(description = "Per encrypted column progress, in processing order.") List<Column> columns) {

	/** Progress of one column. */
	@Schema(name = "CryptoColumnProgress", description = "Progress of one encrypted column inside a run.")
	public record Column(
			@Schema(description = "The encrypted column as table.column.", example = "tenant_gateways.credentials_encrypted") String name,
			@Schema(description = "PENDING (not started), RUNNING or DONE.", example = "DONE") String state,
			@Schema(description = "Current pass over the column: 1 is the forward pass, 2 and 3 retry the rows a normal request changed meanwhile.", example = "1") int pass,
			@Schema(description = "Rows re-encrypted under the active key (in a dry run: rows that would be).", example = "40") long processed,
			@Schema(description = "Rows left untouched per failure code: UNKNOWN_KEY (key id not configured), CORRUPT (cannot be decrypted "
					+ "or failed verification) and CONFLICT (changed or locked by a normal request during the last pass).",
					example = "{\"UNKNOWN_KEY\": 0, \"CORRUPT\": 1, \"CONFLICT\": 0}") Map<String, Long> failed) {
	}

	static RotationRunResponse from(RotationRun run) {
		List<Column> columns = run.getProgress().columns().stream().map(c -> {
			Map<String, Long> failed = new LinkedHashMap<>();
			failed.put("UNKNOWN_KEY", c.unknownKey());
			failed.put("CORRUPT", c.corrupt());
			failed.put("CONFLICT", c.conflict());
			return new Column(c.name(), c.state().name(), c.pass(), c.processed(), failed);
		}).toList();
		return new RotationRunResponse(run.getPublicId(), run.getStatus().name(), run.isDryRun(), run.getActiveKeyId(),
				run.getBatchSize(), run.isCancelRequested(), run.getStartedAt(), run.getFinishedAt(), columns);
	}
}
