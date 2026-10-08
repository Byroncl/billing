package com.kodicia.billing.crypto;

import com.kodicia.billing.gateways.service.CredentialsCipher;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds the operator's key rotation status: exact counts per key id for every registered column (one statement each), the
 * keys that may be retired and the last run. Key ids only: no key material, ciphertext or plaintext ever reaches it.
 *
 * <p><b>Retirement rule.</b> A key other than the active one is listed in {@code retirableKeyIds} only when NO stored value uses
 * it in ANY registered column. {@code k0} is also the key of every LEGACY (unprefixed) value, so it is listed only when the
 * {@code legacy} count is 0 as well. Rows under an {@code unknown} key id do not hold any configured key.
 */
@Service
public class CryptoStatusService {

	/** The id that also stands for every legacy (unprefixed) value. */
	static final String LEGACY_KEY_ID = "k0";

	private final CredentialsCipher cipher;
	private final EncryptedColumns columns;
	private final RotationRunRepository runs;

	public CryptoStatusService(CredentialsCipher cipher, EncryptedColumns columns, RotationRunRepository runs) {
		this.cipher = cipher;
		this.columns = columns;
		this.runs = runs;
	}

	@Transactional(readOnly = true)
	public CryptoStatusResponse status() {
		List<String> ids = cipher.keyIds();
		String active = cipher.activeKeyId();
		List<CryptoStatusResponse.Column> perColumn = new ArrayList<>();
		for (EncryptedColumn column : columns.all()) {
			perColumn.add(new CryptoStatusResponse.Column(column.name(), column.countByKeyId(ids)));
		}
		List<String> retirable = new ArrayList<>();
		for (String id : ids) {
			if (!id.equals(active) && perColumn.stream().allMatch(column -> unused(column.counts(), id))) {
				retirable.add(id);
			}
		}
		RotationRunResponse last = runs.findFirstByOrderByIdDesc().map(RotationRunResponse::from).orElse(null);
		return new CryptoStatusResponse(ids, active, perColumn, retirable, last);
	}

	private static boolean unused(Map<String, Long> counts, String id) {
		if (counts.getOrDefault(id, 0L) != 0) {
			return false;
		}
		return !id.equals(LEGACY_KEY_ID) || counts.getOrDefault("legacy", 0L) == 0;
	}
}
