package org.finos.fluxnova.bpm.engine.ai.agent.discovery.autoconfigure;

import org.finos.fluxnova.bpm.engine.ai.agent.autoconfigure.AgentConfigAutoConfiguration;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.AdHocSubProcessCatalogueBuilder;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.AgentContextSpecBuilder;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.AgentToolCatalogueBuilder;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.AgentToolEntryContributor;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.BpmnExtensionContextSpecBuilder;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.lifecycle.AgentDiscoveryUndeployListener;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.registry.AgentContextSpecRegistry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.registry.AgentToolCatalogueRegistry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.runtime.AgentContextResolver;
import org.finos.fluxnova.bpm.engine.ai.agent.registry.AgentConfigRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

@AutoConfiguration(after = AgentConfigAutoConfiguration.class)
public class AgentDiscoveryAutoConfiguration {

    /**
     * The default catalogue builder. Any {@link AgentToolEntryContributor} beans, typically
     * contributed by plugins that provide custom tool activity types, are consulted in
     * {@link org.springframework.core.annotation.Order} order.
     */
    @Bean
    @ConditionalOnMissingBean
    public AgentToolCatalogueBuilder agentToolCatalogueBuilder(
            ObjectProvider<AgentToolEntryContributor> contributors) {
        return new AdHocSubProcessCatalogueBuilder(contributors.orderedStream().toList());
    }

    @Bean
    @ConditionalOnMissingBean
    public AgentContextSpecBuilder agentContextSpecExtractor() {
        return new BpmnExtensionContextSpecBuilder();
    }

    @Bean
    @ConditionalOnMissingBean
    public AgentToolCatalogueRegistry agentToolCatalogueRegistry(AgentConfigRegistry agentConfigRegistry,
                                                                  AgentToolCatalogueBuilder catalogueBuilder) {
        return new AgentToolCatalogueRegistry(agentConfigRegistry, catalogueBuilder);
    }

    @Bean
    @ConditionalOnMissingBean
    public AgentContextSpecRegistry agentContextSpecRegistry(AgentConfigRegistry agentConfigRegistry,
                                                              AgentContextSpecBuilder extractor) {
        return new AgentContextSpecRegistry(agentConfigRegistry, extractor);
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
