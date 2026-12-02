# Fluxnova Metrics Plugin

A process engine plugin that exposes Fluxnova BPM engine metrics through
[Micrometer](https://micrometer.io), so they can be scraped by Prometheus or exported to any
Micrometer-supported monitoring system.

## Metrics

All metrics are monotonic counters, read from the engine's in-memory meters.

| Metric | Engine metric |
|---|---|
| `fluxnova_process_instance_start_total` | `root-process-instance-start` |
| `fluxnova_activity_instance_start_total` | `activity-instance-start` |
| `fluxnova_activity_instance_end_total` | `activity-instance-end` |
| `fluxnova_job_acquisition_attempts_total` | `job-acquisition-attempt` |
| `fluxnova_job_acquired_total` | `job-acquired-success` |
| `fluxnova_job_acquire_failure_total` | `job-acquired-failure` |
| `fluxnova_job_execution_rejected_total` | `job-execution-rejected` |
| `fluxnova_job_successful_total` | `job-successful` |
| `fluxnova_job_failed_total` | `job-failed` |
| `fluxnova_job_locked_exclusive_total` | `job-locked-exclusive` |
| `fluxnova_decision_instances_total` | `executed-decision-instances` |
| `fluxnova_decision_elements_total` | `executed-decision-elements` |

Prometheus counters reset when the application restarts; use `rate()` / `increase()` in queries.

Not exposed: history-cleanup counts and unique task workers. The engine writes these straight to
the database rather than to an in-memory meter; query them with
`ManagementService#createMetricsQuery()`.

Engine metrics must be enabled (`metricsEnabled`, the default). If they are disabled, nothing is
registered.

## Spring Boot

Add the plugin and a Micrometer registry alongside the Fluxnova starter:

```xml
<dependency>
  <groupId>org.finos.fluxnova.plugins</groupId>
  <artifactId>fluxnova-metrics-plugin</artifactId>
  <version>${fluxnova-metrics-plugin.version}</version>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
  <groupId>io.micrometer</groupId>
  <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
```

Expose the scrape endpoint:

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health, prometheus
```

The plugin is auto-configured and binds to the application's `MeterRegistry`. Secure
`/actuator/prometheus` as you would any other actuator endpoint.

| Property | Default | Description |
|---|---|---|
| `fluxnova.bpm.plugin.metrics.enabled` | `true` | Set to `false` to disable the plugin. |

To customise, declare your own `MetricsProcessEnginePlugin` bean; the auto-configured one backs off.

## Without Spring Boot

Register the plugin with the engine configuration and give it a registry. If no registry is set,
Micrometer's global registry (`Metrics.globalRegistry`) is used.

```java
MetricsProcessEnginePlugin plugin = new MetricsProcessEnginePlugin(prometheusMeterRegistry);
processEngineConfiguration.getProcessEnginePlugins().add(plugin);
```

Or in `bpm.cfg.xml` / `processes.xml`:

```xml
<plugin>
  <class>org.finos.fluxnova.plugin.metrics.MetricsProcessEnginePlugin</class>
</plugin>
```

## Dashboard

A sample Grafana dashboard built on these metrics is available in the Fluxnova examples repository.
