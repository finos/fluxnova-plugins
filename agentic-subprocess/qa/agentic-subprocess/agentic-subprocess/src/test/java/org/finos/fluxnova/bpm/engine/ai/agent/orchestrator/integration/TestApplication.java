package org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.integration;

import org.finos.fluxnova.bpm.engine.ai.agent.llm.autoconfigure.AgentLlmOrchestratorAutoConfiguration;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Runs the agentic-subprocess modules on their real auto-configuration, with one exclusion:
 * {@link AgentLlmOrchestratorAutoConfiguration}. It registers {@code AgentProviderParseListener}, which rejects
 * the test BPMN's {@code provider="test"} at deploy time. The test mocks {@code LlmService} instead; the real LLM
 * path is covered by the agentic-llm-connector integration test.
 */
@SpringBootApplication(exclude = AgentLlmOrchestratorAutoConfiguration.class)
public class TestApplication {
}
