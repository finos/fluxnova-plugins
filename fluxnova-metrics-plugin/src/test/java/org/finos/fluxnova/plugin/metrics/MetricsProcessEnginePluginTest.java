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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.finos.fluxnova.bpm.engine.ProcessEngine;
import org.finos.fluxnova.bpm.engine.ProcessEngineConfiguration;
import org.finos.fluxnova.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.finos.fluxnova.bpm.model.bpmn.Bpmn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MetricsProcessEnginePluginTest {

  private ProcessEngine processEngine;

  @AfterEach
  void closeEngine() {
    if (processEngine != null) {
      processEngine.close();
    }
  }

  @Test
  void bindsEngineMetricsToConfiguredRegistryOnEngineBuild() {
    MeterRegistry registry = new SimpleMeterRegistry();
    StandaloneInMemProcessEngineConfiguration config = new StandaloneInMemProcessEngineConfiguration();
    config.setJdbcUrl("jdbc:h2:mem:metrics-plugin-test;DB_CLOSE_DELAY=1000");
    config.setDatabaseSchemaUpdate(ProcessEngineConfiguration.DB_SCHEMA_UPDATE_CREATE_DROP);
    config.setJobExecutorActivate(false);
    config.getProcessEnginePlugins().add(new MetricsProcessEnginePlugin(registry));

    processEngine = config.buildProcessEngine();

    assertNotNull(registry.find("fluxnova_job_successful_total").functionCounter());

    processEngine.getRepositoryService().createDeployment()
        .addModelInstance("p.bpmn", Bpmn.createExecutableProcess("p").startEvent().endEvent().done())
        .deploy();
    processEngine.getRuntimeService().startProcessInstanceByKey("p");

    assertEquals(1.0, registry.find("fluxnova_process_instance_start_total").functionCounter().count());
    assertEquals(2.0, registry.find("fluxnova_activity_instance_end_total").functionCounter().count());
  }

  @Test
  void fallsBackToGlobalRegistryWhenNoneSet() {
    assertSame(io.micrometer.core.instrument.Metrics.globalRegistry,
        new MetricsProcessEnginePlugin().getMeterRegistry());
  }
}
