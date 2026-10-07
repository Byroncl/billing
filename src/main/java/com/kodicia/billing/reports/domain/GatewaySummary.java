package com.kodicia.billing.reports.domain;

/** The {@link Summary} of the transactions that went through one gateway. */
public record GatewaySummary(String gatewayCode, Summary summary) {
}
