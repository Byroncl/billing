package com.kodicia.billing.roles.service;

import com.kodicia.billing.roles.domain.Role;
import java.util.List;
import java.util.UUID;

/**
 * A role as the role APIs show it: the role, the PUBLIC id of its tenant (null for a global role) and every permission code
 * it holds, sorted. No internal id leaves the service layer in this record.
 */
public record RoleView(Role role, UUID tenantPublicId, List<String> permissions) {
}
