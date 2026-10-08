package com.kodicia.billing.transactions.service;

import com.kodicia.billing.tenants.domain.TenantNotFoundException;
import com.kodicia.billing.transactions.domain.RefundNotFoundException;
import com.kodicia.billing.transactions.dto.AdminRefundFilter;
import com.kodicia.billing.transactions.repository.AdminRefundRepository;
import com.kodicia.billing.transactions.repository.AdminRefundRow;
import com.kodicia.billing.transactions.repository.AdminTransactionRepository;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cross-tenant reads of refunds for staff (any tenant is allowed). A constant number of statements: the list is one data and one
 * count statement (plus the tenant lookup when filtered by tenant), a single refund is one statement.
 */
@Service
@Transactional(readOnly = true)
public class AdminRefundQueries {

	private final AdminRefundRepository refunds;
	private final AdminTransactionRepository tenants;

	public AdminRefundQueries(AdminRefundRepository refunds, AdminTransactionRepository tenants) {
		this.refunds = refunds;
		this.tenants = tenants;
	}

	/** @throws TenantNotFoundException when {@code tenantPublicId} is given and unknown */
	public Page<AdminRefundRow> list(UUID tenantPublicId, AdminRefundFilter filter, Pageable pageable) {
		Long tenantId = null;
		if (tenantPublicId != null) {
			tenantId = tenants.findTenantId(tenantPublicId).orElseThrow(() -> new TenantNotFoundException(tenantPublicId));
		}
		return refunds.search(tenantId, filter, pageable);
	}

	/** @throws RefundNotFoundException for an unknown refund */
	public AdminRefundRow get(UUID publicId) {
		return refunds.findByPublicId(publicId).orElseThrow(RefundNotFoundException::new);
	}
}
