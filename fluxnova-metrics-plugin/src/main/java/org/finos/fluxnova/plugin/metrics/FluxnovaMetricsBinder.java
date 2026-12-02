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

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

import org.finos.fluxnova.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.finos.fluxnova.bpm.engine.impl.metrics.Meter;
import org.finos.fluxnova.bpm.engine.impl.metrics.MetricsRegistry;
import org.finos.fluxnova.bpm.engine.management.Metrics;

/**
 * Bridges Fluxnova BPM engine metrics into Micrometer, so they are exposed through any configured
 * Micrometer registry (for example {@code /actuator/prometheus} under Spring Boot).
 *
 * <p>Each metric is a {@link FunctionCounter} backed by the engine's in-memory diagnostics meter,
 * which accumulates monotonically. Engine metrics that are created as db-only meters (job executor
 * metrics and activity-instance-end) get a diagnostics copy so they are monotonic too; the DB
 * reporter resets db meters on every flush.
 *
 * <p>Metrics the engine only writes straight to the database (history-cleanup counts and unique
 * task workers) have no in-memory meter and are therefore not exposed here; query them through
 * {@code ManagementService#createMetricsQuery()}.
 */
public class FluxnovaMetricsBinder implements MeterBinder {

    private static final String DESCRIPTION_SUFFIX = " (Fluxnova BPM engine)";
    private final ProcessEngineConfigurationImpl engineConfiguration;

    public FluxnovaMetricsBinder(ProcessEngineConfigurationImpl engineConfiguration) {
        this.engineConfiguration = engineConfiguration;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        MetricsRegistry metricsRegistry = engineConfiguration.getMetricsRegistry();
        if (metricsRegistry == null) {
            // engine metrics are disabled (metricsEnabled=false)
            return;
        }

        // --- Process instance metrics ---
        bindCounter(registry, metricsRegistry, Metrics.ROOT_PROCESS_INSTANCE_START,
                "fluxnova_process_instance_start_total",
                "Total number of root process instances started");

        // --- Activity / flow-node metrics ---
        bindCounter(registry, metricsRegistry, Metrics.ACTIVTY_INSTANCE_START,
                "fluxnova_activity_instance_start_total",
                "Total number of activity instances started");
        bindCounter(registry, metricsRegistry, Metrics.ACTIVTY_INSTANCE_END,
                "fluxnova_activity_instance_end_total",
                "Total number of activity instances completed or terminated");

        // --- Job executor metrics ---
        bindCounter(registry, metricsRegistry, Metrics.JOB_ACQUISITION_ATTEMPT,
                "fluxnova_job_acquisition_attempts_total",
                "Total number of job-acquisition cycles performed by the job executor");
        bindCounter(registry, metricsRegistry, Metrics.JOB_ACQUIRED_SUCCESS,
                "fluxnova_job_acquired_total",
                "Total number of jobs successfully acquired (selected and locked)");
        bindCounter(registry, metricsRegistry, Metrics.JOB_ACQUIRED_FAILURE,
                "fluxnova_job_acquire_failure_total",
                "Total number of jobs where acquisition was attempted but locking failed");
        bindCounter(registry, metricsRegistry, Metrics.JOB_EXECUTION_REJECTED,
                "fluxnova_job_execution_rejected_total",
                "Total number of jobs rejected for execution due to thread-pool saturation");
        bindCounter(registry, metricsRegistry, Metrics.JOB_SUCCESSFUL,
                "fluxnova_job_successful_total",
                "Total number of jobs completed successfully");
        bindCounter(registry, metricsRegistry, Metrics.JOB_FAILED,
                "fluxnova_job_failed_total",
                "Total number of job executions that ended in failure");
        bindCounter(registry, metricsRegistry, Metrics.JOB_LOCKED_EXCLUSIVE,
                "fluxnova_job_locked_exclusive_total",
                "Total number of exclusive jobs immediately locked and executed inline");

        // --- Decision (DMN) metrics ---
        bindCounter(registry, metricsRegistry, Metrics.EXECUTED_DECISION_INSTANCES,
                "fluxnova_decision_instances_total",
                "Total number of DMN decision instances evaluated");
        bindCounter(registry, metricsRegistry, Metrics.EXECUTED_DECISION_ELEMENTS,
                "fluxnova_decision_elements_total",
                "Total number of DMN decision elements evaluated");
    }

    private void bindCounter(MeterRegistry registry,
                             MetricsRegistry metricsRegistry,
                             String engineMetricName,
                             String prometheusName,
                             String description) {
        Meter meter = diagnosticsMeterFor(metricsRegistry, engineMetricName);
        if (meter == null) {
            return;
        }
        FunctionCounter.builder(prometheusName, meter, m -> (double) m.get())
                .description(description + DESCRIPTION_SUFFIX)
                .register(registry);
    }

    /**
     * Returns the monotonic diagnostics meter for a metric, adding one for metrics the engine
     * created as db-only. The engine's {@code markOccurrence} updates both maps, so the copy
     * accumulates from then on. Diagnostics reporting reads only a fixed list of metrics, so the
     * extra entries do not change what it reports.
     *
     * @return the diagnostics meter, or {@code null} if the engine does not track this metric
     */
    private static Meter diagnosticsMeterFor(MetricsRegistry metricsRegistry, String engineMetricName) {
        Meter meter = metricsRegistry.getDiagnosticsMeters().get(engineMetricName);
        if (meter == null && metricsRegistry.getDbMeterByName(engineMetricName) != null) {
            meter = metricsRegistry.getDiagnosticsMeters().computeIfAbsent(engineMetricName, Meter::new);
        }
        return meter;
    }
}
