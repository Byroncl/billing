package com.kodicia.billing.ops;

import com.kodicia.billing.platform.domain.PlatformUserNotFoundException;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.transactions.domain.RefundReason;
import com.kodicia.billing.transactions.domain.RefundRefusedException;
import com.kodicia.billing.transactions.service.RefundService;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A staff member requests a refund of any tenant's transaction (T35b). It adds NO refund rule: everything (the lock, the checks, the
 * idempotency, the reservation, the job, the history event) is {@link RefundService#create}, called here with the platform user as
 * requester; this class only adds the audit row.
 *
 * <p><b>Audit rule.</b> One {@code REFUND_REQUEST} row per ACCEPTED creation, written inside the creating database transaction
 * (the hook of {@link RefundService#create(RefundService.CreateRefund, java.util.function.Consumer)}), so the refund and its row
 * commit or roll back together. The row is aimed at the TRANSACTION (the public id of the refunded transaction, the one object
 * that exists for refusals too) and names the REFUND as the related id. A replay of an idempotent request records nothing (the
 * creation was already audited). A refusal for the state of the payment or the gateway ({@link RefundRefusedException}, the
 * 409s) is audited with the fixed result {@code STATE_NOT_ALLOWED} in its own short transaction AFTER the refused one rolled
 * back (nothing was recorded, so there is nothing to commit with it); the reason is the 409 text the caller received. No row for
 * an unknown transaction (404, no target), an invalid amount, reason or key (400/422), a reused key (422), a lock timeout (503)
 * or a missing permission (403).
 */
@Service
public class AdminRefundService {

	private final RefundService refunds;
	private final AdminAuditService audit;
	private final PlatformUserRepository platformUsers;
	private final TransactionTemplate transactionTemplate;

	public AdminRefundService(RefundService refunds, AdminAuditService audit, PlatformUserRepository platformUsers,
			PlatformTransactionManager transactionManager) {
		this.refunds = refunds;
		this.audit = audit;
		this.platformUsers = platformUsers;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	/**
	 * @param amount null means everything that is still refundable
	 * @param idempotencyKey the caller's header value or null; scoped to the acting platform user
	 * @throws RefundRefusedException (409) after writing the refusal's audit row
	 * @throws com.kodicia.billing.transactions.domain.TransactionNotFoundException (404) for an unknown transaction
	 */
	public RefundService.Created create(UUID actorPublicId, UUID transactionPublicId, BigDecimal amount, RefundReason reason,
			String idempotencyKey) {
		Long actor = platformUsers.findByPublicId(actorPublicId)
				.orElseThrow(() -> new PlatformUserNotFoundException(actorPublicId)).getId();
		try {
			return refunds.create(RefundService.CreateRefund.byStaff(transactionPublicId, amount, reason, actor, idempotencyKey),
					created -> audit.record(actor, AdminAction.REFUND_REQUEST, AuditTargetType.TRANSACTION,
							created.transactionPublicId(), created.refund().getPublicId(), AuditResult.OK));
		}
		catch (RefundRefusedException refused) {
			transactionTemplate.executeWithoutResult(status -> audit.record(actor, AdminAction.REFUND_REQUEST,
					AuditTargetType.TRANSACTION, transactionPublicId, AuditResult.forRefundRefusal(refused.refusal())));
			throw refused;
		}
	}
}
