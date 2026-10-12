package com.kodicia.billing.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.transactions.domain.RefundRefusedException.Refusal;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** The enum is the single list of result codes since V33: the column holds 30 characters and each refusal has a code. */
class AuditResultTest {

	@Test
	void everyCodeFitsTheColumn() {
		assertThat(Arrays.stream(AuditResult.values()).map(Enum::name)).allSatisfy(name -> assertThat(name.length()).isLessThanOrEqualTo(30));
	}

	@Test
	void theCodesWrittenBeforeV33KeepTheirNames() {
		assertThat(Arrays.stream(AuditResult.values()).map(Enum::name)).contains("OK", "STATE_NOT_ALLOWED", "TRANSACTION_FINAL",
				"TRANSACTION_NOT_FINAL", "JOB_IN_FLIGHT", "RATE_LIMITED");
	}

	@Test
	void everyRefundRefusalHasItsOwnCode() {
		for (Refusal refusal : Refusal.values()) {
			assertThat(AuditResult.forRefundRefusal(refusal).name()).isEqualTo(refusal.name());
		}
	}

	@Test
	void theFinerCodesKeepTheSentencesOfTheCodeTheyRefine() {
		for (AuditResult finer : new AuditResult[] { AuditResult.JOB_DONE, AuditResult.JOB_PROCESSING, AuditResult.JOB_SKIPPED }) {
			assertThat(OpsConflictException.refused(AdminAction.OUTBOX_RETRY, finer).getMessage())
					.isEqualTo(OpsConflictException.RETRY_STATE);
			assertThat(OpsConflictException.refused(AdminAction.OUTBOX_CANCEL, finer).getMessage())
					.isEqualTo(OpsConflictException.CANCEL_STATE);
		}
		for (AuditResult finer : new AuditResult[] { AuditResult.NO_WEBHOOK_JOB, AuditResult.JOB_SKIPPED }) {
			assertThat(OpsConflictException.refused(AdminAction.WEBHOOK_REDELIVER, finer).getMessage())
					.isEqualTo(OpsConflictException.REDELIVER_STATE);
			assertThat(OpsConflictException.refundRedeliveryRefused(finer).getMessage())
					.isEqualTo(OpsConflictException.REFUND_REDELIVER_STATE);
		}
		assertThat(OpsConflictException.refundRedeliveryRefused(AuditResult.REFUND_NOT_FINAL).getMessage())
				.isEqualTo(OpsConflictException.REFUND_REDELIVER_STATE);
	}
}
