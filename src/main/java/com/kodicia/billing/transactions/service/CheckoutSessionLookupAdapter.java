package com.kodicia.billing.transactions.service;

import com.kodicia.billing.auth.CheckoutSessionAccess;
import com.kodicia.billing.auth.CheckoutSessionLookup;
import com.kodicia.billing.transactions.repository.CheckoutSessionRepository;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Implements the auth module's port so the checkout filter can authenticate widget requests by token hash. */
@Component
public class CheckoutSessionLookupAdapter implements CheckoutSessionLookup {

	private final CheckoutSessionRepository sessions;

	public CheckoutSessionLookupAdapter(CheckoutSessionRepository sessions) {
		this.sessions = sessions;
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<CheckoutSessionAccess> findByTokenHash(String tokenHash) {
		return sessions.findByTokenHash(tokenHash).map(s -> new CheckoutSessionAccess(s.getId(), s.getPublicId(),
				s.getTenantId(), CheckoutSessionAccess.State.valueOf(s.getStatus().name()), s.getExpiresAt(),
				s.getCompletedAt(), s.getApiKeyId()));
	}
}
