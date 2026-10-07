package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.ReportStatusBucketsTest;

/** Merchant and admin report buckets (pending, canceled, expired), unchanged, on real PostgreSQL. */
@PostgresTest
class PgReportStatusBucketsTest extends ReportStatusBucketsTest {
}
