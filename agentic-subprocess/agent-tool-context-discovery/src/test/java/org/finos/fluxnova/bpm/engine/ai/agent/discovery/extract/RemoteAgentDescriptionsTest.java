package org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract;

import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RemoteAgentDescriptionsTest {

    @ParameterizedTest
    @CsvSource({
            "http://localhost:8085/ai-agents/aml-agent/tasks/send,          http://localhost:8085/ai-agents/aml-agent",
            "http://localhost:8085/ai-agents/aml-agent/tasks/send/,         http://localhost:8085/ai-agents/aml-agent",
            "http://localhost:8085/ai-agents/aml-agent/tasks/sendSubscribe, http://localhost:8085/ai-agents/aml-agent",
            "http://localhost:8085/ai-agents/aml-agent,                     http://localhost:8085/ai-agents/aml-agent",
            "http://localhost:8085/ai-agents/aml-agent/,                    http://localhost:8085/ai-agents/aml-agent",
            "http://localhost:8085/tasks/send,                              http://localhost:8085",
            "http://host/agent/tasks/sender,                                http://host/agent/tasks/sender"
    })
    void cardBaseUrl_stripsTaskEndpointAndTrailingSlash(String input, String expected) {
        assertEquals(expected, RemoteAgentDescriptions.cardBaseUrl(input));
    }

    @Test
    void cardBaseUrl_nullOrBlank_returnsNull() {
        assertNull(RemoteAgentDescriptions.cardBaseUrl(null));
        assertNull(RemoteAgentDescriptions.cardBaseUrl("  "));
    }

    @Test
    void isExpression_detectsDollarAndHashExpressions() {
        assertTrue(RemoteAgentDescriptions.isExpression("${amlAgentUrl}"));
        assertTrue(RemoteAgentDescriptions.isExpression("#{bean.url}"));
        assertTrue(RemoteAgentDescriptions.isExpression("http://${host}/agent"));
        assertFalse(RemoteAgentDescriptions.isExpression("http://localhost/agent"));
        assertFalse(RemoteAgentDescriptions.isExpression(null));
    }

    @Test
    void fetchCard_usesDerivedBaseUrl() {
        AgentCardCache cache = mock(AgentCardCache.class);
        when(cache.getOrFetch("http://localhost:8085/ai-agents/aml-agent", "aml-agent")).thenReturn(Optional.empty());

        RemoteAgentDescriptions.fetchCard(cache, "http://localhost:8085/ai-agents/aml-agent/tasks/send", "aml-agent");

        verify(cache).getOrFetch("http://localhost:8085/ai-agents/aml-agent", "aml-agent");
    }

    @Test
    void fetchCard_unresolvedExpressionOrNoCache_returnsEmptyWithoutFetching() {
        AgentCardCache cache = mock(AgentCardCache.class);

        assertTrue(RemoteAgentDescriptions.fetchCard(cache, "${amlAgentUrl}", null).isEmpty());
        assertTrue(RemoteAgentDescriptions.fetchCard(null, "http://host/agent", null).isEmpty());
        verifyNoInteractions(cache);
    }
}
