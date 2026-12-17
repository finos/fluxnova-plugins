package org.finos.fluxnova.bpm.engine.ai.agent.discovery.registry;

import org.finos.fluxnova.bpm.engine.AuthorizationException;
import org.finos.fluxnova.bpm.engine.RepositoryService;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.AgentToolCatalogueBuilder;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolCatalogue;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolEntry;
import org.finos.fluxnova.bpm.engine.ai.agent.model.AgentConfig;
import org.finos.fluxnova.bpm.engine.ai.agent.registry.AgentConfigRegistry;
import org.finos.fluxnova.bpm.engine.exception.NotFoundException;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.ProcessDefinitionEntity;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;
import org.finos.fluxnova.bpm.engine.repository.ProcessDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AgentToolCatalogueRegistryTest {

    private static final String PROC_DEF_ID = "creditCheck:1:abc";
    private static final String AGENT_ELEMENT_ID = "creditCheckAgent";
    private static final String TOOL_SCOPE_ID = "toolScope1";

    @Mock
    private RepositoryService repositoryService;

    @Mock
    private AgentConfigRegistry agentConfigRegistry;

    @Mock
    private AgentToolCatalogueBuilder catalogueBuilder;

    private AgentToolCatalogueRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new AgentToolCatalogueRegistry(agentConfigRegistry, catalogueBuilder);
    }

    private AgentConfig config() {
        return config(TOOL_SCOPE_ID);
    }

    private AgentConfig config(String toolScopeElementId) {
        return new AgentConfig(PROC_DEF_ID, AGENT_ELEMENT_ID, "anthropic", "claude-sonnet-4-6",
                "You are a credit analyst.", toolScopeElementId);
    }

    private ProcessDefinitionEntity procDefWithScope(String scopeId) {
        ProcessDefinitionEntity procDef = new ProcessDefinitionEntity();
        procDef.setId(PROC_DEF_ID);
        procDef.createActivity(scopeId);
        return procDef;
    }

    private AgentToolCatalogue catalogue() {
        return new AgentToolCatalogue(PROC_DEF_ID, TOOL_SCOPE_ID, List.of(
                new AgentToolEntry("task1", "Task 1", "desc", Set.of(), Set.of())));
    }

    @Nested
    class ConfigResolution {

        @Test
        void resolve_whenNoAgentConfig_returnsEmpty() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.empty());

            Optional<AgentToolCatalogue> result = registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);

            assertTrue(result.isEmpty());
            verifyNoInteractions(repositoryService);
        }
    }

    @Nested
    class ProcessDefinitionLookup {

        @Test
        void resolve_whenAgentConfigExists_returnsBuilderResult() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.of(config()));
            ProcessDefinitionEntity procDef = procDefWithScope(TOOL_SCOPE_ID);
            when(repositoryService.getProcessDefinition(PROC_DEF_ID)).thenReturn(procDef);
            AgentToolCatalogue expected = catalogue();
            when(catalogueBuilder.build(any(ActivityImpl.class))).thenReturn(expected);

            Optional<AgentToolCatalogue> result = registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);

            assertTrue(result.isPresent());
            assertEquals(expected, result.get());
        }
    }

    @Nested
    class MissingProcessDefinition {

        @Test
        void resolve_whenNotFoundException_returnsEmpty() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.of(config()));
            when(repositoryService.getProcessDefinition(PROC_DEF_ID))
                    .thenThrow(new NotFoundException("not found"));

            assertTrue(registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID).isEmpty());
        }

        @Test
        void resolve_whenIncorrectType_returnsEmpty() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.of(config()));
            ProcessDefinition processDefinition = mock(ProcessDefinition.class);
            when(repositoryService.getProcessDefinition(PROC_DEF_ID))
                    .thenReturn(processDefinition);

            assertTrue(registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID).isEmpty());
        }
    }

    @Nested
    class UnauthorizedAccess {

        @Test
        void resolve_whenAuthorizationException_returnsEmpty() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.of(config()));
            when(repositoryService.getProcessDefinition(PROC_DEF_ID))
                    .thenThrow(new AuthorizationException("denied"));

            assertTrue(registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID).isEmpty());
        }
    }

    @Nested
    class MissingScopeActivity {

        @Test
        void resolve_whenScopeActivityNotFound_returnsEmpty() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.of(config()));
            ProcessDefinitionEntity procDef = new ProcessDefinitionEntity(); // no activities
            procDef.setId(PROC_DEF_ID);
            when(repositoryService.getProcessDefinition(PROC_DEF_ID)).thenReturn(procDef);

            assertTrue(registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID).isEmpty());
            verifyNoInteractions(catalogueBuilder);
        }
    }

    @Nested
    class BuilderInvocation {

        @Test
        void resolve_passesCorrectActivityImplToBuilder() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.of(config()));
            ProcessDefinitionEntity procDef = procDefWithScope(TOOL_SCOPE_ID);
            when(repositoryService.getProcessDefinition(PROC_DEF_ID)).thenReturn(procDef);
            when(catalogueBuilder.build(any(ActivityImpl.class))).thenReturn(catalogue());

            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);

            verify(catalogueBuilder).build(argThat(activity ->
                    TOOL_SCOPE_ID.equals(activity.getId())));
        }
    }

    @Nested
    class CachingBehavior {

        @Test
        void resolve_calledTwice_scansOnlyOnce() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.of(config()));
            ProcessDefinitionEntity procDef = procDefWithScope(TOOL_SCOPE_ID);
            when(repositoryService.getProcessDefinition(PROC_DEF_ID)).thenReturn(procDef);
            when(catalogueBuilder.build(any(ActivityImpl.class))).thenReturn(catalogue());

            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);
            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);

            verify(catalogueBuilder, times(1)).build(any());
        }

        @Test
        void resolve_unregisterAll_clearsCache() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.of(config()));
            ProcessDefinitionEntity procDef = procDefWithScope(TOOL_SCOPE_ID);
            when(repositoryService.getProcessDefinition(PROC_DEF_ID)).thenReturn(procDef);
            when(catalogueBuilder.build(any(ActivityImpl.class))).thenReturn(catalogue());

            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);
            registry.unregisterAll();

            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.empty());
            assertTrue(registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID).isEmpty());
        }

        @Test
        void resolve_afterUnregisterAll_rescans() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.of(config()));
            ProcessDefinitionEntity procDef = procDefWithScope(TOOL_SCOPE_ID);
            when(repositoryService.getProcessDefinition(PROC_DEF_ID)).thenReturn(procDef);
            when(catalogueBuilder.build(any(ActivityImpl.class))).thenReturn(catalogue());

            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);
            registry.unregisterAll();

            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);

            verify(catalogueBuilder, times(2)).build(any());
        }

        @Test
        void resolve_whenNoAgentConfig_isCached_doesNotRescanOnSecondCall() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.empty());

            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);
            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);

            verify(agentConfigRegistry, times(1)).resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);
        }

        @Test
        void resolve_whenScopeActivityNotFound_isCached_doesNotRescanOnSecondCall() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.of(config()));
            ProcessDefinitionEntity procDef = new ProcessDefinitionEntity(); // no activities
            procDef.setId(PROC_DEF_ID);
            when(repositoryService.getProcessDefinition(PROC_DEF_ID)).thenReturn(procDef);

            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);
            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);

            verify(repositoryService, times(1)).getProcessDefinition(PROC_DEF_ID);
        }
    }

    @Nested
    class CacheIdentityBasedOnToolScopeId {

        @Test
        void resolve_multipleAgentsWithSameToolScope_buildsCatalogueOnlyOnce() {
            String agentA = "agentA";
            String agentB = "agentB";
            String sharedScope = "sharedScope";

            AgentConfig configA = new AgentConfig(PROC_DEF_ID, agentA, "anthropic", "claude-sonnet-4-6",
                    "prompt A", sharedScope);
            AgentConfig configB = new AgentConfig(PROC_DEF_ID, agentB, "anthropic", "claude-sonnet-4-6",
                    "prompt B", sharedScope);

            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, agentA)).thenReturn(Optional.of(configA));
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, agentB)).thenReturn(Optional.of(configB));
            ProcessDefinitionEntity procDef = procDefWithScope(sharedScope);
            when(repositoryService.getProcessDefinition(PROC_DEF_ID)).thenReturn(procDef);
            AgentToolCatalogue expected = new AgentToolCatalogue(PROC_DEF_ID, sharedScope, List.of());
            when(catalogueBuilder.build(any(ActivityImpl.class))).thenReturn(expected);

            Optional<AgentToolCatalogue> resultA = registry.resolve(repositoryService, PROC_DEF_ID, agentA);
            Optional<AgentToolCatalogue> resultB = registry.resolve(repositoryService, PROC_DEF_ID, agentB);

            assertTrue(resultA.isPresent());
            assertTrue(resultB.isPresent());
            assertSame(resultA.get(), resultB.get());
            verify(catalogueBuilder, times(1)).build(any());
        }

        @Test
        void resolve_differentToolScopes_buildsSeparateCatalogues() {
            String agentA = "agentA";
            String agentB = "agentB";
            String scopeA = "scopeA";
            String scopeB = "scopeB";

            AgentConfig configA = new AgentConfig(PROC_DEF_ID, agentA, "anthropic", "claude-sonnet-4-6",
                    "prompt A", scopeA);
            AgentConfig configB = new AgentConfig(PROC_DEF_ID, agentB, "anthropic", "claude-sonnet-4-6",
                    "prompt B", scopeB);

            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, agentA)).thenReturn(Optional.of(configA));
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, agentB)).thenReturn(Optional.of(configB));
            ProcessDefinitionEntity procDef = new ProcessDefinitionEntity();
            procDef.setId(PROC_DEF_ID);
            procDef.createActivity(scopeA);
            procDef.createActivity(scopeB);
            when(repositoryService.getProcessDefinition(PROC_DEF_ID)).thenReturn(procDef);

            AgentToolCatalogue catA = new AgentToolCatalogue(PROC_DEF_ID, scopeA, List.of());
            AgentToolCatalogue catB = new AgentToolCatalogue(PROC_DEF_ID, scopeB, List.of());
            when(catalogueBuilder.build(argThat(a -> a != null && scopeA.equals(a.getId())))).thenReturn(catA);
            when(catalogueBuilder.build(argThat(a -> a != null && scopeB.equals(a.getId())))).thenReturn(catB);

            Optional<AgentToolCatalogue> resultA = registry.resolve(repositoryService, PROC_DEF_ID, agentA);
            Optional<AgentToolCatalogue> resultB = registry.resolve(repositoryService, PROC_DEF_ID, agentB);

            assertTrue(resultA.isPresent());
            assertTrue(resultB.isPresent());
            assertEquals(scopeA, resultA.get().elementId());
            assertEquals(scopeB, resultB.get().elementId());
            verify(catalogueBuilder, times(2)).build(any());
        }
    }

    @Nested
    class Invalidation {

        private void stubResolvableScope() {
            when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID)).thenReturn(Optional.of(config()));
            when(repositoryService.getProcessDefinition(PROC_DEF_ID)).thenReturn(procDefWithScope(TOOL_SCOPE_ID));
        }

        @Test
        void invalidateAll_rebuildsCatalogueOnNextResolve() {
            stubResolvableScope();
            AgentToolCatalogue before = catalogue();
            AgentToolCatalogue after = new AgentToolCatalogue(PROC_DEF_ID, TOOL_SCOPE_ID, List.of(
                    new AgentToolEntry("task1", "Task 1", "desc\nSkills:\n  - pep-check", Set.of(), Set.of())));
            when(catalogueBuilder.build(any(ActivityImpl.class))).thenReturn(before, after);

            assertSame(before, registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID).orElseThrow());
            registry.invalidateAll();

            assertSame(after, registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID).orElseThrow());
            // and the rebuilt catalogue is cached again
            assertSame(after, registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID).orElseThrow());
            verify(catalogueBuilder, times(2)).build(any());
        }

        @Test
        void invalidateAll_preservesResolvedAgentToScopeMapping() {
            stubResolvableScope();
            when(catalogueBuilder.build(any(ActivityImpl.class))).thenReturn(catalogue());

            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);
            registry.invalidateAll();
            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);

            verify(agentConfigRegistry, times(1)).resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);
        }

        @Test
        void invalidateAll_beforeAnyResolve_isHarmless() {
            stubResolvableScope();
            when(catalogueBuilder.build(any(ActivityImpl.class))).thenReturn(catalogue());

            registry.invalidateAll();

            assertTrue(registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID).isPresent());
        }

        @Test
        void invalidationDuringBuild_doesNotThrow_andResultIsNotCached() {
            // Simulates the agent card change listener firing on the engine thread while
            // the catalogue is being built (G3: previously clear() ran inside compute()).
            stubResolvableScope();
            AgentToolCatalogue staleBuild = catalogue();
            AgentToolCatalogue freshBuild = new AgentToolCatalogue(PROC_DEF_ID, TOOL_SCOPE_ID, List.of());
            when(catalogueBuilder.build(any(ActivityImpl.class)))
                    .thenAnswer(inv -> {
                        registry.invalidateAll();
                        return staleBuild;
                    })
                    .thenReturn(freshBuild);

            Optional<AgentToolCatalogue> first =
                    assertDoesNotThrow(() -> registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID));
            assertSame(staleBuild, first.orElseThrow(), "caller still gets the catalogue it built");

            Optional<AgentToolCatalogue> second = registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);
            assertSame(freshBuild, second.orElseThrow(), "build overlapping an invalidation must not be cached");
            verify(catalogueBuilder, times(2)).build(any());
        }

        @Test
        void unregisterAll_alsoDropsResolvedAgentMapping() {
            stubResolvableScope();
            when(catalogueBuilder.build(any(ActivityImpl.class))).thenReturn(catalogue());

            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);
            registry.unregisterAll();
            registry.resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);

            verify(agentConfigRegistry, times(2)).resolve(repositoryService, PROC_DEF_ID, AGENT_ELEMENT_ID);
        }
    }

    @Nested
    class Concurrency {

        @Test
        void concurrentResolveAndInvalidate_neverReturnsEmptyOrThrows() throws Exception {
            // G3: inner maps used to be plain HashMaps read outside the lock, which could
            // produce a spurious miss ("No AgentToolCatalogue found") under contention.
            String[] agents = {"agentA", "agentB", "agentC", "agentD"};
            String[] scopes = {"scopeA", "scopeB", "scopeC", "scopeD"};
            ProcessDefinitionEntity procDef = new ProcessDefinitionEntity();
            procDef.setId(PROC_DEF_ID);
            for (int i = 0; i < agents.length; i++) {
                procDef.createActivity(scopes[i]);
                when(agentConfigRegistry.resolve(repositoryService, PROC_DEF_ID, agents[i])).thenReturn(Optional.of(
                        new AgentConfig(PROC_DEF_ID, agents[i], "anthropic", "claude-sonnet-4-6", "p", scopes[i])));
            }
            when(repositoryService.getProcessDefinition(PROC_DEF_ID)).thenReturn(procDef);

            AgentToolCatalogueRegistry concurrentRegistry = new AgentToolCatalogueRegistry(agentConfigRegistry,
                    scope -> new AgentToolCatalogue(PROC_DEF_ID, scope.getId(), List.of()));

            int threads = 8;
            int iterations = 500;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger misses = new AtomicInteger();
            List<Future<?>> futures = new ArrayList<>();
            try {
                for (int t = 0; t < threads; t++) {
                    int threadIndex = t;
                    futures.add(pool.submit(() -> {
                        start.await();
                        for (int i = 0; i < iterations; i++) {
                            int idx = (threadIndex + i) % agents.length;
                            Optional<AgentToolCatalogue> result =
                                    concurrentRegistry.resolve(repositoryService, PROC_DEF_ID, agents[idx]);
                            if (result.isEmpty() || !scopes[idx].equals(result.get().elementId())) {
                                misses.incrementAndGet();
                            }
                            if (threadIndex == 0 && i % 10 == 0) {
                                concurrentRegistry.invalidateAll();
                            }
                        }
                        return null;
                    }));
                }
                start.countDown();
                for (Future<?> f : futures) {
                    f.get(30, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }

            assertEquals(0, misses.get(), "resolve must never miss or return the wrong scope");
        }
    }
}
