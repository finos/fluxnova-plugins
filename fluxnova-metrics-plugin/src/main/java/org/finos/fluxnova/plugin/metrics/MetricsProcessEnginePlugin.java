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
package org.finos.fluxnova.plugin.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import org.finos.fluxnova.bpm.engine.impl.cfg.AbstractProcessEnginePlugin;
import org.finos.fluxnova.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;

/**
 * A process engine plugin that exposes Fluxnova engine metrics through Micrometer.
 *
 * <p>After the engine configuration has been initialised (so its {@code MetricsRegistry} exists),
 * the plugin binds a {@link FluxnovaMetricsBinder} to the configured {@link MeterRegistry}. If no
 * registry has been set, Micrometer's global composite registry is used.
 *
 * <p><strong>Usage outside Spring Boot (programmatic / bpm.cfg.xml):</strong>
 *
 * <pre>
 * MetricsProcessEnginePlugin plugin = new MetricsProcessEnginePlugin();
 * plugin.setMeterRegistry(prometheusMeterRegistry);
 * config.getProcessEnginePlugins().add(plugin);
 * </pre>
 *
 * <p>Under Spring Boot the plugin is registered automatically by
 * {@link org.finos.fluxnova.plugin.metrics.spring.MetricsPluginAutoConfiguration}.
 */
public class MetricsProcessEnginePlugin extends AbstractProcessEnginePlugin {

  private MeterRegistry meterRegistry;

  public MetricsProcessEnginePlugin() {
  }

  public MetricsProcessEnginePlugin(MeterRegistry meterRegistry) {
    this.meterRegistry = meterRegistry;
  }

  @Override
  public void postInit(ProcessEngineConfigurationImpl config) {
    new FluxnovaMetricsBinder(config).bindTo(getMeterRegistry());
  }

  /**
   * @return the registry metrics are bound to; Micrometer's global registry if none was set
   */
  public MeterRegistry getMeterRegistry() {
    return meterRegistry != null ? meterRegistry : io.micrometer.core.instrument.Metrics.globalRegistry;
  }

  public void setMeterRegistry(MeterRegistry meterRegistry) {
    this.meterRegistry = meterRegistry;
  }
}
