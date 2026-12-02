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

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.finos.fluxnova.plugin.metrics.MetricsProcessEnginePlugin;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class MetricsPluginAutoConfigurationTest {

  private final ApplicationContextRunner runner = new ApplicationContextRunner()
      .withConfiguration(AutoConfigurations.of(MetricsPluginAutoConfiguration.class));

  @Test
  void registersPluginUsingApplicationMeterRegistry() {
    MeterRegistry registry = new SimpleMeterRegistry();
    runner.withBean(MeterRegistry.class, () -> registry).run(context -> {
      assertThat(context).hasSingleBean(MetricsProcessEnginePlugin.class);
      assertThat(context.getBean(MetricsProcessEnginePlugin.class).getMeterRegistry()).isSameAs(registry);
    });
  }

  @Test
  void fallsBackToGlobalRegistryWithoutMeterRegistryBean() {
    runner.run(context -> assertThat(context.getBean(MetricsProcessEnginePlugin.class).getMeterRegistry())
        .isSameAs(io.micrometer.core.instrument.Metrics.globalRegistry));
  }

  @Test
  void canBeDisabledByProperty() {
    runner.withPropertyValues("fluxnova.bpm.plugin.metrics.enabled=false")
        .run(context -> assertThat(context).doesNotHaveBean(MetricsProcessEnginePlugin.class));
  }

  @Test
  void backsOffWhenUserDefinesPlugin() {
    MetricsProcessEnginePlugin custom = new MetricsProcessEnginePlugin();
    runner.withBean(MetricsProcessEnginePlugin.class, () -> custom)
        .run(context -> assertThat(context.getBean(MetricsProcessEnginePlugin.class)).isSameAs(custom));
  }
}
