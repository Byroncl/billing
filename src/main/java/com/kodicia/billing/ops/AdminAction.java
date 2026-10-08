package com.kodicia.billing.ops;

/**
 * What a staff member did through the admin API: the closed list of audited actions, and the SINGLE source of truth of the
 * values the audit table accepts (since V30 the table has no list CHECK on {@code action}, so a later feature adds its
 * values here and needs no migration). {@code WEBHOOK_REDELIVER} is the redelivery of a webhook (T38b). The role actions
 * (T40b2) are written by the role and assignment APIs in the same transaction as the change: {@code ROLE_CREATE},
 * {@code ROLE_UPDATE} and {@code ROLE_DELETE} are aimed at a role ({@link AuditTargetType#ROLE}); {@code ROLE_ASSIGN} and
 * {@code ROLE_UNASSIGN} are aimed at the user (target) and name the role as the related id, one row per role added or
 * removed.
 */
public enum AdminAction {
	OUTBOX_RETRY, OUTBOX_CANCEL, WEBHOOK_REDELIVER, ROLE_CREATE, ROLE_UPDATE, ROLE_DELETE, ROLE_ASSIGN, ROLE_UNASSIGN
}
