package org.finos.fluxnova.bpm.engine.ai.agent.discovery.autoconfigure;

import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardCache;
import org.finos.fluxnova.bpm.engine.ai.agent.autoconfigure.AgentConfigAutoConfiguration;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.AdHocSubProcessCatalogueBuilder;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.AgentContextSpecBuilder;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.AgentToolCatalogueBuilder;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.BpmnExtensionContextSpecBuilder;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.lifecycle.AgentDiscoveryUndeployListener;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.registry.AgentContextSpecRegistry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.registry.AgentToolCatalogueRegistry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.runtime.AgentContextResolver;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.runtime.RemoteAgentToolEnricher;
import org.finos.fluxnova.bpm.engine.ai.agent.registry.AgentConfigRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

@AutoConfiguration(after = AgentConfigAutoConfiguration.class)
public class AgentDiscoveryAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public AgentToolCatalogueBuilder agentToolCatalogueBuilder(AgentCardCache agentCardCache) {
        return new AdHocSubProcessCatalogueBuilder(agentCardCache);
    }

    @Bean
    @ConditionalOnMissingBean
    public AgentContextSpecBuilder agentContextSpecExtractor() {
        return new BpmnExtensionContextSpecBuilder();
    }

    @Bean
    @ConditionalOnMissingBean
    public AgentToolCatalogueRegistry agentToolCatalogueRegistry(AgentConfigRegistry agentConfigRegistry,
                                                                  AgentToolCatalogueBuilder catalogueBuilder,
                                                                  AgentCardCache agentCardCache) {
        AgentToolCatalogueRegistry registry =
                new AgentToolCatalogueRegistry(agentConfigRegistry, catalogueBuilder);
        // When a remote agent's card content changes on refresh, invalidate cached
        // catalogues so they rebuild with the updated agent metadata (e.g. new skills).
        // Catalogues are resolved lazily at orchestration time, so this reaches new
        // instances and in-flight instances that have not yet entered the agentic scope.
        agentCardCache.addChangeListener(
                (baseUrl, previous, updated) -> registry.invalidateAll());
        return registry;
    }

    @Bean
    @ConditionalOnMissingBean
    public AgentContextSpecRegistry agentContextSpecRegistry(AgentConfigRegistry agentConfigRegistry,
                                                              AgentContextSpecBuilder extractor) {
        return new AgentContextSpecRegistry(agentConfigRegistry, extractor);
    }

    @Bean
    @ConditionalOnMissingBean
    public RemoteAgentToolEnricher remoteAgentToolEnricher(AgentCardCache agentCardCache) {
        return new RemoteAgentToolEnricher(agentCardCache);
    }

    @Bean
    @ConditionalOnMissingBean
    public AgentContextResolver agentContextResolver() {
        return new AgentContextResolver();
    }

    @Bean
    @ConditionalOnMissingBean
    public AgentDiscoveryUndeployListener agentDiscoveryUndeployListener(
            AgentToolCatalogueRegistry catalogueRegistry,
            AgentContextSpecRegistry contextSpecRegistry) {
        return new AgentDiscoveryUndeployListener(catalogueRegistry, contextSpecRegistry);
    }
}