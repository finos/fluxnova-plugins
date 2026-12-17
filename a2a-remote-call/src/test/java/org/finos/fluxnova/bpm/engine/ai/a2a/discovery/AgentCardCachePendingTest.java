package org.finos.fluxnova.bpm.engine.ai.a2a.discovery;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link AgentCardCache#registerPending}: registering a URL makes no network call, the next
 * {@link AgentCardCache#refreshAll()} fetches it, and its first arrival notifies listeners
 * (so cached tool catalogues built without the card are rebuilt).
 */
class AgentCardCachePendingTest {

    private static WireMockServer wireMock;

    private AgentCardCache cache;
    private final List<AgentCard> notified = new ArrayList<>();

    @BeforeAll
    static void start() {
        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMock.start();
    }

    @AfterAll
    static void stop() {
        wireMock.stop();
    }

    @BeforeEach
    void setUp() {
        wireMock.resetAll();
        wireMock.stubFor(get(urlEqualTo("/agent/.well-known/agent-card.json")).willReturn(okJson("""
                {"name":"aml-agent","description":"AML","protocolVersion":"0.3.0",
                 "skills":[{"name":"screening","description":"Screens"}]}
                """)));
        cache = new AgentCardCache(RestClient.builder().build());
        cache.addChangeListener((baseUrl, previous, updated) -> {
            assertNull(previous);
            notified.add(updated);
        });
    }

    @Test
    void registerPending_doesNoIo_andRefreshAllFetchesAndNotifies() {
        String baseUrl = wireMock.baseUrl() + "/agent";

        cache.registerPending(baseUrl, null);

        wireMock.verify(0, getRequestedFor(anyUrl()));
        assertTrue(cache.getCached(baseUrl).isEmpty());

        assertEquals(1, cache.refreshAll());

        assertEquals("aml-agent", cache.getCached(baseUrl).orElseThrow().name());
        assertEquals(1, notified.size());
    }

    @Test
    void registerPending_firstFetchThroughGetOrFetchAlsoNotifies() {
        String baseUrl = wireMock.baseUrl() + "/agent";

        cache.registerPending(baseUrl, null);
        cache.getOrFetch(baseUrl, null);

        assertEquals(1, notified.size());
    }

    @Test
    void registerPending_ignoresAlreadyCachedAndBlankUrls() {
        String baseUrl = wireMock.baseUrl() + "/agent";
        cache.getOrFetch(baseUrl, null);

        cache.registerPending(baseUrl, null);
        cache.registerPending(" ", null);
        cache.registerPending(null, null);

        assertEquals(0, cache.refreshAll());
        assertTrue(notified.isEmpty(), "a plain first fetch without earlier pending/failed state does not notify");
    }
}
