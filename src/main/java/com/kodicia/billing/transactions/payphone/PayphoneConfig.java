package com.kodicia.billing.transactions.payphone;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Wiring of the Payphone provider, kept inside its own package so the shared code never mentions it. The API client,
 * adapter and credentials rule are component-scanned from this package; this class enables the
 * {@code kodicia.gateways.payphone.*} properties they need.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PayphoneProperties.class)
class PayphoneConfig {
}
