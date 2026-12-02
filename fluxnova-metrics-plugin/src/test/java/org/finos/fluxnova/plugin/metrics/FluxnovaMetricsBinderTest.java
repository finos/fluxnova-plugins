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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.finos.fluxnova.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.finos.fluxnova.bpm.engine.impl.metrics.MetricsRegistry;
import org.finos.fluxnova.bpm.engine.management.Metrics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FluxnovaMetricsBinderTest {

  private static final List<String> EXPECTED_COUNTERS = List.of(
      "fluxnova_process_instance_start_total",
      "fluxnova_activity_instance_start_total",
      "fluxnova_activity_instance_end_total",
      "fluxnova_job_acquisition_attempts_total",
      "fluxnova_job_acquired_total",
      "fluxnova_job_acquire_failure_total",
      "fluxnova_job_execution_rejected_total",
      "fluxnova_job_successful_total",
      "fluxnova_job_failed_total",
      "fluxnova_job_locked_exclusive_total",
      "fluxnova_decision_instances_total",
      "fluxnova_decision_elements_total");

  private MetricsRegistry metricsRegistry;
  private MeterRegistry meterRegistry;

  @BeforeEach
  void setUp() {
    metricsRegistry = new MetricsRegistry();
    // Mirrors ProcessEngineConfigurationImpl#initDefaultMetrics
    metricsRegistry.createMeter(Metrics.ACTIVTY_INSTANCE_START);
    metricsRegistry.createDbMeter(Metrics.ACTIVTY_INSTANCE_END);
    metricsRegistry.createDbMeter(Metrics.JOB_ACQUISITION_ATTEMPT);
    metricsRegistry.createDbMeter(Metrics.JOB_ACQUIRED_SUCCESS);
    metricsRegistry.createDbMeter(Metrics.JOB_ACQUIRED_FAILURE);
    metricsRegistry.createDbMeter(Metrics.JOB_SUCCESSFUL);
    metricsRegistry.createDbMeter(Metrics.JOB_FAILED);
    metricsRegistry.createDbMeter(Metrics.JOB_LOCKED_EXCLUSIVE);
    metricsRegistry.createDbMeter(Metrics.JOB_EXECUTION_REJECTED);
    metricsRegistry.createMeter(Metrics.ROOT_PROCESS_INSTANCE_START);
    metricsRegistry.createMeter(Metrics.EXECUTED_DECISION_INSTANCES);
    metricsRegistry.createMeter(Metrics.EXECUTED_DECISION_ELEMENTS);

    meterRegistry = new SimpleMeterRegistry();
    new FluxnovaMetricsBinder(configWith(metricsRegistry)).bindTo(meterRegistry);
  }

  @Test
  void allExpectedCountersAreRegistered() {
    for (String name : EXPECTED_COUNTERS) {
      assertNotNull(meterRegistry.find(name).functionCounter(), name);
    }
  }

  @Test
  void counterReflectsEngineOccurrences() {
    metricsRegistry.markOccurrence(Metrics.ROOT_PROCESS_INSTANCE_START, 3);

    assertEquals(3.0, counter("fluxnova_process_instance_start_total").count());
  }

  @Test
  void dbOnlyCounterStaysMonotonicAcrossDbReporterFlush() {
    metricsRegistry.markOccurrence(Metrics.JOB_SUCCESSFUL, 4);
    // DbMetricsReporter resets db meters on each flush
    metricsRegistry.getDbMeterByName(Metrics.JOB_SUCCESSFUL).getAndClear();
    metricsRegistry.markOccurrence(Metrics.JOB_SUCCESSFUL, 2);

    assertEquals(6.0, counter("fluxnova_job_successful_total").count());
  }

  @Test
  void untrackedMetricsAreSkipped() {
    MeterRegistry registry = new SimpleMeterRegistry();
    new FluxnovaMetricsBinder(configWith(new MetricsRegistry())).bindTo(registry);

    assertTrue(registry.getMeters().isEmpty());
  }

  @Test
  void nothingIsBoundWhenEngineMetricsAreDisabled() {
    MeterRegistry registry = new SimpleMeterRegistry();
    new FluxnovaMetricsBinder(configWith(null)).bindTo(registry);

    assertNull(registry.find("fluxnova_process_instance_start_total").functionCounter());
  }

  private FunctionCounter counter(String name) {
    FunctionCounter counter = meterRegistry.find(name).functionCounter();
    assertNotNull(counter, name);
    return counter;
  }

  private static ProcessEngineConfigurationImpl configWith(MetricsRegistry metricsRegistry) {
    ProcessEngineConfigurationImpl config = mock(ProcessEngineConfigurationImpl.class);
    when(config.getMetricsRegistry()).thenReturn(metricsRegistry);
    return config;
  }
}
