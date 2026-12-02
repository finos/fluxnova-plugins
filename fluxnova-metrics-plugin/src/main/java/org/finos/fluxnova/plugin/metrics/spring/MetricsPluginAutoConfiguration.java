/*
 * Copyright 2026 FINOS
 *
 * The source files in this repository are made available under the Apache License Version 2.0.
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Fluxnova uses and includes third-party dependencies published under various licenses.
 * By downloading and using Fluxnova artifacts, you agree to their terms and conditions.
 */
package org.finos.fluxnova.plugin.metrics.spring;

import io.micrometer.core.instrument.MeterRegistry;
import org.finos.fluxnova.plugin.metrics.MetricsProcessEnginePlugin;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * Spring Boot auto-configuration for the Fluxnova metrics plugin.
 *
 * <p>Registers a {@link MetricsProcessEnginePlugin} bean, which the Fluxnova Spring Boot starter
 * picks up along with all other {@code ProcessEnginePlugin} beans. The plugin binds engine metrics
 * to the application's {@link MeterRegistry} (normally provided by Spring Boot Actuator), falling
 * back to Micrometer's global registry if none is defined.
 *
 * <p>Disable with {@code fluxnova.bpm.plugin.metrics.enabled=false}, or replace by declaring your
 * own {@link MetricsProcessEnginePlugin} bean.
 */
@AutoConfiguration
@ConditionalOnClass(MeterRegistry.class)
@ConditionalOnProperty(prefix = "fluxnova.bpm.plugin.metrics", name = "enabled", matchIfMissing = true)
public class MetricsPluginAutoConfiguration {

  @Bean
  @ConditionalOnMissingBean(MetricsProcessEnginePlugin.class)
  public MetricsProcessEnginePlugin metricsProcessEnginePlugin(ObjectProvider<MeterRegistry> meterRegistry) {
    return new MetricsProcessEnginePlugin(meterRegistry.getIfAvailable());
  }
}
