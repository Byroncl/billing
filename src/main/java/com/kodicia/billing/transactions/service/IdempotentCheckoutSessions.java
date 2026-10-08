package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.CredentialsCipher;
import com.kodicia.billing.observability.KodiciaMetrics;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.CheckoutSessionNotFoundException;
import com.kodicia.billing.transactions.domain.IdempotencyKey;
import com.kodicia.billing.transactions.domain.IdempotencyKeyInProgressException;
import com.kodicia.billing.transactions.domain.IdempotencyKeyReusedException;
import com.kodicia.billing.transactions.dto.CreateCheckoutSessionRequest;
import com.kodicia.billing.transactions.repository.CheckoutSessionRepository;
import com.kodicia.billing.transactions.repository.IdempotencyKeyRepository;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates a checkout session at most once per (API key, Idempotency-Key). The key lookup, the creation and the key
 * insert are ONE database transaction: a failed creation (limits, gateway, validation) leaves no key behind, and a
 * replay returns the stored result without re-running limits or gateway checks.
 *
 * <p>Racing requests are arbitrated by the unique (api_key_id, idem_key) constraint. The loser's insert waits for the
 * winner's commit and then fails; that failure is translated to {@link IdempotencyKeyInProgressException} (HTTP 409)
 * and the whole loser transaction, including its own session, is rolled back, so retrying later is safe (the retry
 * finds the committed key and replays). No statement runs after the failed insert, which matters on PostgreSQL where
 * a failed statement aborts the transaction.
 */
@Service
public class IdempotentCheckoutSessions {

	private final IdempotencyKeyRepository keys;
	private final CheckoutSessionRepository sessions;
	private final CheckoutSessionService sessionService;
	private final GatewayResolver gateways;
	private final CredentialsCipher cipher;
	private final IdempotencyProperties properties;
	private final Clock clock;
	private final TenantLimitLock tenantLock;

	public IdempotentCheckoutSessions(IdempotencyKeyRepository keys, CheckoutSessionRepository sessions,
			CheckoutSessionService sessionService, GatewayResolver gateways, CredentialsCipher cipher,
			IdempotencyProperties properties, Clock clock, TenantLimitLock tenantLock) {
		this.tenantLock = tenantLock;
		this.keys = keys;
		this.sessions = sessions;
		this.sessionService = sessionService;
		this.gateways = gateways;
		this.cipher = cipher;
		this.properties = properties;
		this.clock = clock;
	}

	/** The created (or replayed) session and whether it is a replay of an earlier request. */
	public record Result(CheckoutSessionService.Created created, boolean replayed) {
	}

	/**
	 * Scope is the creating API key: another key of the same tenant using the same string has its own, independent
	 * record and session. A replay (same key, same string, same body) returns the stored session untouched.
	 */
	@Transactional
	public Result createOrReplay(Long tenantId, Long apiKeyId, String key, CreateCheckoutSessionRequest request) {
		// Lock order: tenant lock first, then the idempotency key row, always (creation re-acquires it as a no-op).
		tenantLock.acquire(tenantId);
		String requestHash = IdempotencyKeys.requestHash(request);
		Instant now = clock.instant();
		Optional<IdempotencyKey> existing = keys.findByApiKeyIdAndIdemKey(apiKeyId, key);
		if (existing.isPresent()) {
			IdempotencyKey record = existing.get();
			if (!record.isExpiredAt(now)) {
				if (!MessageDigest.isEqual(record.getRequestHash().getBytes(java.nio.charset.StandardCharsets.UTF_8),
						requestHash.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
					throw new IdempotencyKeyReusedException();
				}
				KodiciaMetrics.idempotencyReplay();
				return new Result(replay(record), true);
			}
			// Expired but not yet cleaned: treated as absent, its row is replaced.
			keys.deleteByRecordId(record.getId());
		}
		CheckoutSessionService.Created created = sessionService.create(tenantId, apiKeyId, request.externalId(),
				request.amount(), request.description(), request.gatewayCode(), request.metadata(),
				request.effectiveExpiresInSeconds());
		try {
			keys.saveAndFlush(IdempotencyKey.create(tenantId, apiKeyId, key, requestHash, created.session().getId(),
					cipher.encrypt(created.token()), now, now.plus(properties.ttl())));
		}
		catch (DataIntegrityViolationException | CannotAcquireLockException e) {
			throw new IdempotencyKeyInProgressException();
		}
		return new Result(created, false);
	}

	private CheckoutSessionService.Created replay(IdempotencyKey record) {
		CheckoutSession session = sessions.findById(record.getCheckoutSessionId())
				.orElseThrow(CheckoutSessionNotFoundException::new);
		TenantGateway gateway = gateways.byIds(List.of(session.getTenantGatewayId())).get(session.getTenantGatewayId());
		return new CheckoutSessionService.Created(session, gateway, cipher.decrypt(record.getTokenEncrypted()));
	}
}
