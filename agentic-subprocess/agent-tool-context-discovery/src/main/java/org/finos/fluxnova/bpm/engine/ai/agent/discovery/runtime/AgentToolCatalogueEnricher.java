package org.finos.fluxnova.bpm.engine.ai.agent.discovery.runtime;

import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolCatalogue;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.ExecutionEntity;

/**
 * Extension point for adjusting the tool catalogue on each orchestration turn.
 *
 * <p>The tool catalogue is built once per process definition and shared by all instances,
 * so it cannot contain values that depend on a running execution, for example a tool
 * description derived from an expression such as {@code ${agentUrl}}. Enrichers are applied
 * by the orchestrator to the resolved catalogue on every turn, against the agentic scope
 * execution, before the catalogue is sent to the LLM.
 *
 * <p>Implementations must not modify the catalogue passed in (it is cached and shared);
 * they return the same instance when nothing changes, or a new catalogue otherwise. They
 * run inside the orchestration transaction, so they must be fast and must not perform
 * blocking I/O such as network calls. A failing enricher is logged and skipped.
 */
@FunctionalInterface
public interface AgentToolCatalogueEnricher {

    /**
     * @param catalogue      the catalogue resolved for this turn; never {@code null}
     * @param scopeExecution the execution of the agentic scope
     * @return the catalogue to use for this turn; never {@code null}
     */
    AgentToolCatalogue enrich(AgentToolCatalogue catalogue, ExecutionEntity scopeExecution);
}
