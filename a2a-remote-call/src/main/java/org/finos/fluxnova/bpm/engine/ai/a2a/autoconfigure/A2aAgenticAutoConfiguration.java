package org.finos.fluxnova.bpm.engine.ai.a2a.autoconfigure;

import org.finos.fluxnova.bpm.engine.ai.a2a.agentic.A2aToolCatalogueEnricher;
import org.finos.fluxnova.bpm.engine.ai.a2a.agentic.A2aToolEntryContributor;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardCache;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardRefreshScheduler;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.registry.AgentToolCatalogueRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Plugs A2A remote agents into the agentic ad-hoc subprocess, through its extension points.
 *
 * <p>Active only when the agentic subprocess ({@code agent-tool-context-discovery}) is on the
 * classpath. It contributes:
 * <ul>
 *   <li>{@link A2aToolEntryContributor} — describes {@code a2a-remote} tool activities to the
 *       LLM (agent card name, description and skills; {@code prompt} argument);</li>
 *   <li>{@link A2aToolCatalogueEnricher} — does the same per turn for tools with EL URLs;</li>
 *   <li>a listener that invalidates the cached tool catalogues when an agent card changes or
 *       first becomes available.</li>
 * </ul>
 * The remote calls themselves are not routed through the agentic subprocess: the orchestrator
 * starts an {@code a2a-remote} activity like any other tool and the activity makes the call.
 */
@AutoConfiguration(after = A2aRemoteCallAutoConfiguration.class,
        afterName = "org.finos.fluxnova.bpm.engine.ai.agent.discovery.autoconfigure.AgentDiscoveryAutoConfiguration")
@ConditionalOnClass(name = "org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.AgentToolEntryContributor")
public class A2aAgenticAutoConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(A2aAgenticAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    public A2aToolEntryContributor a2aToolEntryContributor(AgentCardCache agentCardCache,
                                                           AgentCardRefreshScheduler agentCardRefreshScheduler) {
        return new A2aToolEntryContributor(agentCardCache, agentCardRefreshScheduler);
    }

    @Bean
    @ConditionalOnMissingBean
    public A2aToolCatalogueEnricher a2aToolCatalogueEnricher(AgentCardCache agentCardCache,
                                                             AgentCardRefreshScheduler agentCardRefreshScheduler) {
        return new A2aToolCatalogueEnricher(agentCardCache, agentCardRefreshScheduler);
    }

    /**
     * When an agent card changes on refresh, or arrives for the first time, cached tool
     * catalogues are rebuilt on their next access so the LLM sees the current description.
     */
    @Bean
    public SmartInitializingSingleton a2aCatalogueInvalidationOnAgentCardChange(
            AgentCardCache agentCardCache,
            ObjectProvider<AgentToolCatalogueRegistry> catalogueRegistry) {
        return () -> catalogueRegistry.ifAvailable(registry -> {
            agentCardCache.addChangeListener((baseUrl, previous, updated) -> registry.invalidateAll());
            LOG.debug("A2A - Tool catalogues are invalidated on agent card changes");
        });
    }
}
