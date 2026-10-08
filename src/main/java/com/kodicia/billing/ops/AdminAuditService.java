package com.kodicia.billing.ops;

import com.kodicia.billing.observability.KodiciaMetrics;
import com.kodicia.billing.platform.domain.PlatformUserNotFoundException;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import java.time.Clock;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The staff audit trail. {@link #record} MUST run inside the transaction of the effect it describes (propagation
 * MANDATORY: calling it without one is a programming error, so an audit row can never be written on its own), which is how
 * "the row and the effect commit or roll back together" is guaranteed. T38b records the webhook redelivery the same way.
 */
@Service
public class AdminAuditService {

	private final AdminAuditLogRepository log;
	private final AdminAuditQueries queries;
	private final PlatformUserRepository platformUsers;
	private final Clock clock;

	public AdminAuditService(AdminAuditLogRepository log, AdminAuditQueries queries, PlatformUserRepository platformUsers,
			Clock clock) {
		this.log = log;
		this.queries = queries;
		this.platformUsers = platformUsers;
		this.clock = clock;
	}

	/** The internal id of the acting platform user (the filter already verified the token and the user). */
	@Transactional(propagation = Propagation.MANDATORY, readOnly = false)
	public Long actorId(UUID platformUserPublicId) {
		return platformUsers.findByPublicId(platformUserPublicId)
				.orElseThrow(() -> new PlatformUserNotFoundException(platformUserPublicId)).getId();
	}

	/**
	 * Appends one audit row in the caller's transaction. An {@link AuditResult#OK} row also counts in
	 * {@code kodicia_admin_actions_total{action}} (refusals are in the audit trail, not in the counter).
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void record(Long platformUserId, AdminAction action, AuditTargetType targetType, UUID targetPublicId,
			AuditResult result) {
		record(platformUserId, action, targetType, targetPublicId, null, result);
	}

	/**
	 * The same, for an action that names a second object: a role assignment is aimed at the user ({@code targetPublicId})
	 * and carries the role as {@code relatedPublicId} (T40b2). The five-argument form above stays exactly as it was.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void record(Long platformUserId, AdminAction action, AuditTargetType targetType, UUID targetPublicId,
			UUID relatedPublicId, AuditResult result) {
		log.save(AdminAuditLog.create(platformUserId, action, targetType, targetPublicId, relatedPublicId, result,
				clock.instant()));
		if (result == AuditResult.OK) {
			KodiciaMetrics.adminAction(action.name());
		}
	}

	/** A page of the audit trail, newest first by default. An unknown {@code platformUserPublicId} is a 404. */
	@Transactional(readOnly = true)
	public Page<AdminAuditQueries.Row> list(AdminAuditQueries.Filter filter, Pageable pageable) {
		if (filter.platformUserPublicId() != null) {
			platformUsers.findByPublicId(filter.platformUserPublicId())
					.orElseThrow(() -> new PlatformUserNotFoundException(filter.platformUserPublicId()));
		}
		return queries.search(filter, pageable);
	}
}
