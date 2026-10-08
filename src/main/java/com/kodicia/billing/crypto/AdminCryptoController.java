package com.kodicia.billing.crypto;

import com.kodicia.billing.roles.RequiresPermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin API (platform bearer token, enforced by the platform filter for the whole {@code /api/v1/admin} prefix) for the
 * encryption key rotation: status, start (re-encrypt) and cancel. Responses carry key ids, counts and states only: never a key,
 * a ciphertext or a plaintext, and no internal numeric id (a run is identified by its public UUID). Today any platform user may
 * call these; a dedicated permission ({@code crypto:rotate}) is planned with the roles work (T40).
 */
@Tag(name = "Admin crypto", description = "Encryption key rotation: which keys exist and where every stored secret stands, "
		+ "and the safe, resumable re-encryption that lets an old key be retired.")
@RestController
@RequestMapping("/api/v1/admin/crypto")
public class AdminCryptoController {

	private final CryptoStatusService status;
	private final RotationRunService runs;

	public AdminCryptoController(CryptoStatusService status, RotationRunService runs) {
		this.status = status;
		this.runs = runs;
	}

	@GetMapping("/status")
	@RequiresPermission("crypto:read")
	@Operation(summary = "Key rotation status", description = "The configured key ids (ids only, never key material), the "
			+ "active key id (the one new secrets are encrypted under) and, for every encrypted column, the exact number of stored "
			+ "values per key id, including `legacy` (written before key rotation existed, read with `k0`) and `unknown` (a key id "
			+ "that is not configured, or a malformed value). `retirableKeyIds` lists the keys other than the active one that no "
			+ "stored value uses in ANY column: only those may be removed from the configuration (`k0` also needs `legacy` = 0). "
			+ "`lastRun` is the most recent re-encryption run with its progress and failure counts per code (`UNKNOWN_KEY`, "
			+ "`CORRUPT`, `CONFLICT`), or null when none was ever started. Nothing secret is returned.")
	public CryptoStatusResponse status() {
		return status.status();
	}

	@PostMapping("/reencrypt")
	@ResponseStatus(HttpStatus.ACCEPTED)
	@RequiresPermission("crypto:rotate")
	@Operation(summary = "Start a re-encryption run", description = "Re-encrypts every stored secret that is not under the active "
			+ "key, one registered column at a time, in batches, in the background (the call returns at once with `202` and the run; "
			+ "poll `GET /api/v1/admin/crypto/status`). Each value is decrypted, encrypted under the active key, VERIFIED by decrypting "
			+ "the result and comparing it in memory, and only then stored with a compare-and-set: a value that a normal request "
			+ "changed meanwhile is never overwritten (it is retried in a bounded follow-up pass). Values that cannot be read "
			+ "(`UNKNOWN_KEY`, `CORRUPT`) are left untouched and counted. With `dryRun=true` it only counts and verifies and writes "
			+ "nothing to the encrypted columns. `409`: a run is already active (only one runs at a time). `422`: every stored "
			+ "secret is already under the active key. `400`: `batchSize` is outside 1 to 1000 or a parameter is malformed. The "
			+ "run survives restarts and database outages and can be canceled.")
	public RotationRunResponse reencrypt(
			@Parameter(description = "true: only count and verify, write nothing to the encrypted columns (default false).")
			@RequestParam(defaultValue = "false") boolean dryRun,
			@Parameter(description = "Rows per batch, 1 to 1000 (default 200).", example = "200")
			@RequestParam(required = false) Integer batchSize) {
		return RotationRunResponse.from(runs.start(dryRun, batchSize));
	}

	@PostMapping("/reencrypt/cancel")
	@RequiresPermission("crypto:rotate")
	@Operation(summary = "Cancel the active re-encryption run", description = "Asks the active run to stop after its current batch "
			+ "(the run ends as CANCELED at the next batch boundary; rows already re-encrypted stay re-encrypted and the rest is "
			+ "untouched, so a new run can continue). Idempotent while the run is still active. `409` when no run is active.")
	public RotationRunResponse cancel() {
		return RotationRunResponse.from(runs.cancel());
	}
}
