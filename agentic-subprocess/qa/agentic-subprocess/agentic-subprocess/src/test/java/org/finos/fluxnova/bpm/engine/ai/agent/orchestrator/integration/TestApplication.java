package org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.integration;

import org.finos.fluxnova.bpm.engine.ai.agent.autoconfigure.AgentConfigAutoConfiguration;
import org.finos.fluxnova.bpm.engine.ai.agent.autoconfigure.AgentToolInvocationAutoConfiguration;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.autoconfigure.AgentDiscoveryAutoConfiguration;
import org.finos.fluxnova.bpm.engine.ai.agent.llm.autoconfigure.AgentLlmOrchestratorAutoConfiguration;
import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.autoconfigure.AgentOrchestratorAutoConfiguration;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// Exclude all plugin auto-configurations — their @ConditionalOnBean checks fail because
// they are evaluated before FluxnovaBpmAutoConfiguration (alphabetical ordering).
// Plugin beans are wired explicitly in TestConfig instead.
// AgentLlmOrchestratorAutoConfiguration is also excluded: it registers AgentProviderParseListener
// which validates provider names at deploy time, but tests mock LlmService directly and
// use provider="test" which has no real registration.
// A2aRemoteCallAutoConfiguration is excluded by name: a2a-remote-call arrives transitively through
// the orchestrator, but declares spring-web as "provided", so it is not on this module's test
// classpath. Spring would fail to introspect the auto-configuration and the whole context would
// not load. These tests do not exercise remote A2A calls.
@SpringBootApplication(exclude = {AgentConfigAutoConfiguration.class,
                AgentDiscoveryAutoConfiguration.class, AgentToolInvocationAutoConfiguration.class,
                AgentLlmOrchestratorAutoConfiguration.class,
                AgentOrchestratorAutoConfiguration.class},
                excludeName = "org.finos.fluxnova.bpm.engine.ai.a2a.autoconfigure.A2aRemoteCallAutoConfiguration")
public class TestApplication {
}
