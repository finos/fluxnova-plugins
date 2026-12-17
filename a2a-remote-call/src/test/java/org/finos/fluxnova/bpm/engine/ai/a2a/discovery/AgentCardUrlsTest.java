package org.finos.fluxnova.bpm.engine.ai.a2a.discovery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

class AgentCardUrlsTest {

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
        assertEquals(expected, AgentCardUrls.cardBaseUrl(input));
    }

    @Test
    void cardBaseUrl_nullOrBlank_returnsNull() {
        assertNull(AgentCardUrls.cardBaseUrl(null));
        assertNull(AgentCardUrls.cardBaseUrl("  "));
    }

    @Test
    void isExpression_detectsDollarAndHashExpressions() {
        assertTrue(AgentCardUrls.isExpression("${amlAgentUrl}"));
        assertTrue(AgentCardUrls.isExpression("#{bean.url}"));
        assertTrue(AgentCardUrls.isExpression("http://${host}/agent"));
        assertFalse(AgentCardUrls.isExpression("http://localhost/agent"));
        assertFalse(AgentCardUrls.isExpression(null));
    }
}
