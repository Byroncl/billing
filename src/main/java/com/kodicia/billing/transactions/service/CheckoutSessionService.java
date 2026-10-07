package com.kodicia.billing.transactions.service;

import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.CheckoutSessionNotFoundException;
import com.kodicia.billing.transactions.repository.CheckoutSessionRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CheckoutSessionService {

	private final CheckoutSessionRepository sessions;
	private final GatewayResolver gateways;
	private final LimitsEnforcer limits;
	private final MetadataValidator metadataValidator;
	private final CheckoutTokens tokens;
	private final Clock clock;
	private final TenantLimitLock tenantLock;

	public CheckoutSessionService(CheckoutSessionRepository sessions, GatewayResolver gateways, LimitsEnforcer limits,
			MetadataValidator metadataValidator, CheckoutTokens tokens, Clock clock, TenantLimitLock tenantLock) {
		this.tenantLock = tenantLock;
		this.sessions = sessions;
		this.gateways = gateways;
		this.limits = limits;
		this.metadataValidator = metadataValidator;
		this.tokens = tokens;
		this.clock = clock;
	}

	/** A persisted session with its gateway and the raw token (available only at creation). */
	public record Created(CheckoutSession session, TenantGateway gateway, String token) {

		/** Never print the token. */
		@Override
		public String toString() {
			return "Created[sessionPublicId=" + session.getPublicId() + "]";
		}
	}

	public record View(CheckoutSession session, TenantGateway gateway) {
	}

	/**
	 * Creates an OPEN session, remembering the API key that created it (the widget public key is checked against it),
	 * after validating metadata size, gateway availability (409) and tenant limits (422).
	 * Only the token's SHA-256 hash is persisted.
	 */
	@Transactional
	public Created create(Long tenantId, Long apiKeyId, String externalId, BigDecimal amount, String description,
			String gatewayCode, Map<String, Object> metadata, int expiresInSeconds) {
		// First statement of the transaction: serializes the limit check with every other creation or payment.
		tenantLock.acquire(tenantId);
		metadataValidator.validate(metadata);
		TenantGateway gateway = gateways.resolveUsable(tenantId, gatewayCode);
		BigDecimal normalized = amount.setScale(2, RoundingMode.UNNECESSARY);
		limits.check(tenantId, normalized);
		CheckoutTokens.GeneratedToken token = tokens.generate();
		// Microsecond precision, as stored: the creation response then equals what is read back (idempotent replays).
		Instant now = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
		CheckoutSession saved = sessions.save(CheckoutSession.create(tenantId, apiKeyId, gateway.getId(), externalId,
				normalized, description, metadata, token.hash(), now.plus(Duration.ofSeconds(expiresInSeconds)), now));
		return new Created(saved, gateway, token.token());
	}

	/** @throws CheckoutSessionNotFoundException when unknown or owned by another tenant */
	@Transactional(readOnly = true)
	public View get(Long tenantId, UUID publicId) {
		CheckoutSession session = sessions.findByPublicIdAndTenantId(publicId, tenantId)
				.orElseThrow(CheckoutSessionNotFoundException::new);
		return new View(session, gateways.byIds(java.util.List.of(session.getTenantGatewayId()))
				.get(session.getTenantGatewayId()));
	}

	/** Widget view of the authenticated session (the filter already verified it is open). */
	@Transactional(readOnly = true)
	public View getById(Long sessionId) {
		CheckoutSession session = sessions.findById(sessionId).orElseThrow(CheckoutSessionNotFoundException::new);
		return new View(session, gateways.byIds(java.util.List.of(session.getTenantGatewayId()))
				.get(session.getTenantGatewayId()));
	}
}
