package org.finos.fluxnova.bpm.engine.ai.a2a.autoconfigure;

import org.finos.fluxnova.bpm.engine.ai.a2a.agentic.A2aToolCatalogueEnricher;
import org.finos.fluxnova.bpm.engine.ai.a2a.agentic.A2aToolEntryContributor;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardCache;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardRefreshScheduler;
import org.finos.fluxnova.bpm.engine.ai.a2a.engine.A2aRemoteCallExecutor;
import org.finos.fluxnova.bpm.engine.ai.a2a.engine.A2aRemoteCallPlugin;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.registry.AgentToolCatalogueRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Spring wiring of {@link A2aRemoteCallAutoConfiguration} and {@link A2aAgenticAutoConfiguration}.
 */
class A2aAutoConfigurationTest {

    @Configuration
    static class Placeholders {
        @Bean
        static PropertySourcesPlaceholderConfigurer placeholders() {
            return new PropertySourcesPlaceholderConfigurer();
        }
    }

    @Configuration
    static class AgenticRegistry {
        @Bean
        AgentToolCatalogueRegistry agentToolCatalogueRegistry() {
            return mock(AgentToolCatalogueRegistry.class);
        }

        @Bean
        AgentCardCache agentCardCache() {
            return mock(AgentCardCache.class);
        }
    }

    private static AnnotationConfigApplicationContext context(Class<?>... configurations) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance());
        context.register(Placeholders.class);
        context.register(configurations);
        context.refresh();
        return context;
    }

    @Test
    void coreBeans_areCreated_withoutEnablingSpringScheduling() {
        try (AnnotationConfigApplicationContext context =
                     context(A2aRemoteCallAutoConfiguration.class)) {
            assertNotNull(context.getBean(A2aRemoteCallPlugin.class));
            assertNotNull(context.getBean(A2aRemoteCallExecutor.class));
            assertNotNull(context.getBean(AgentCardRefreshScheduler.class));
            assertFalse(context.containsBean(
                            "org.springframework.context.annotation.internalScheduledAnnotationProcessor"),
                    "the module must not enable @Scheduled processing in the application context");
        }
    }

    @Test
    void agenticIntegration_contributesExtensionPointBeans_andInvalidatesCataloguesOnCardChange() {
        try (AnnotationConfigApplicationContext context = context(AgenticRegistry.class,
                A2aRemoteCallAutoConfiguration.class, A2aAgenticAutoConfiguration.class)) {
            assertNotNull(context.getBean(A2aToolEntryContributor.class));
            assertNotNull(context.getBean(A2aToolCatalogueEnricher.class));

            AgentCardCache cache = context.getBean(AgentCardCache.class);
            ArgumentCaptor<AgentCardCache.AgentCardChangeListener> listener =
                    ArgumentCaptor.forClass(AgentCardCache.AgentCardChangeListener.class);
            verify(cache).addChangeListener(listener.capture());

            listener.getValue().onAgentCardChanged("http://host/agent", null,
                    new AgentCard("a", "d", null, "0.3.0", List.of()));

            verify(context.getBean(AgentToolCatalogueRegistry.class)).invalidateAll();
        }
    }

    @Test
    void agenticIntegration_withoutCatalogueRegistry_doesNotFail() {
        try (AnnotationConfigApplicationContext context = context(
                A2aRemoteCallAutoConfiguration.class, A2aAgenticAutoConfiguration.class)) {
            assertNotNull(context.getBean(A2aToolEntryContributor.class));
        }
    }
}
