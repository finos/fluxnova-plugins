package org.finos.fluxnova.bpm.engine.ai.a2a.engine;

import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardPrefetcher;
import org.finos.fluxnova.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for service task type registration in {@link A2aRemoteCallPlugin#preInit}.
 */
class A2aRemoteCallPluginTest {

    @Test
    @DisplayName("preInit registers a2a-remote when no custom types are set")
    void preInitCreatesSetAndRegistersType() {
        StandaloneInMemProcessEngineConfiguration config = new StandaloneInMemProcessEngineConfiguration();
        config.setCustomServiceTaskTypes(null);

        new A2aRemoteCallPlugin().preInit(config);

        Set<String> types = config.getCustomServiceTaskTypes();
        assertNotNull(types);
        assertTrue(types.contains("a2a-remote"));
    }

    @Test
    @DisplayName("preInit keeps service task types registered by other plugins")
    void preInitKeepsExistingTypes() {
        StandaloneInMemProcessEngineConfiguration config = new StandaloneInMemProcessEngineConfiguration();
        Set<String> existing = new HashSet<>(Set.of("other-type"));
        config.setCustomServiceTaskTypes(existing);

        new A2aRemoteCallPlugin(null, AgentCardPrefetcher.NONE).preInit(config);

        Set<String> types = config.getCustomServiceTaskTypes();
        assertEquals(Set.of("other-type", "a2a-remote"), types);
    }

    @Test
    @DisplayName("preInit registers the call completion job handler")
    void preInitRegistersCompletionJobHandler() {
        StandaloneInMemProcessEngineConfiguration config = new StandaloneInMemProcessEngineConfiguration();

        new A2aRemoteCallPlugin().preInit(config);

        assertTrue(config.getCustomJobHandlers().stream()
                .anyMatch(handler -> A2aCallCompletionJobHandler.TYPE.equals(handler.getType())));
    }

    @Test
    @DisplayName("preInit is idempotent for the type registration")
    void preInitTwiceRegistersTypeOnce() {
        StandaloneInMemProcessEngineConfiguration config = new StandaloneInMemProcessEngineConfiguration();
        A2aRemoteCallPlugin plugin = new A2aRemoteCallPlugin();

        plugin.preInit(config);
        plugin.preInit(config);

        assertEquals(1, config.getCustomServiceTaskTypes().stream()
                .filter("a2a-remote"::equals).count());
    }
}
