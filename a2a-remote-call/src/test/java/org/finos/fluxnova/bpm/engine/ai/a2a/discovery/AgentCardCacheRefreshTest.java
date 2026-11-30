package org.finos.fluxnova.bpm.engine.ai.a2a.discovery;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentSkill;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for agent card refresh, failure recovery and change notification in
 * {@link AgentCardCache}.
 *
 * <ul>
 *   <li>G1: a URL whose first fetch failed is retried by {@link AgentCardCache#refreshAll()}
 *       and listeners are notified once it succeeds.</li>
 *   <li>G2: an expired entry whose re-fetch fails keeps serving the last-known-good card.</li>
 * </ul>
 */
class AgentCardCacheRefreshTest {

    private static final String CARD_PATH = "/.well-known/agent-card.json";
    /** Short TTL so entries can be expired by a brief sleep. */
    private static final Duration SHORT_TTL = Duration.ofMillis(50);
    private static final Duration LONG_TTL = Duration.ofHours(1);

    private WireMockServer server;
    private String baseUrl;
    private final List<ChangeEvent> events = new CopyOnWriteArrayList<>();

    record ChangeEvent(String baseUrl, AgentCard previous, AgentCard updated) {
    }

    @BeforeEach
    void setUp() {
        server = new WireMockServer(wireMockConfig().dynamicPort());
        server.start();
        baseUrl = server.baseUrl();
        events.clear();
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    // ------------------------------------------------------------------ helpers

    private AgentCardCache cache(Duration ttl) {
        AgentCardCache cache = new AgentCardCache(RestClient.builder().build(), agentRef -> Map.of(), ttl);
        cache.addChangeListener((url, previous, updated) -> events.add(new ChangeEvent(url, previous, updated)));
        return cache;
    }

    private static String cardJson(String... skillNames) {
        StringBuilder skills = new StringBuilder();
        for (int i = 0; i < skillNames.length; i++) {
            if (i > 0) {
                skills.append(',');
            }
            skills.append("{\"name\":\"").append(skillNames[i])
                    .append("\",\"description\":\"").append(skillNames[i]).append(" skill\"}");
        }
        return "{\"name\":\"aml-agent\",\"description\":\"AML agent\",\"protocolVersion\":\"0.3.0\","
                + "\"skills\":[" + skills + "]}";
    }

    private void agentUp(String... skillNames) {
        server.resetMappings();
        server.stubFor(get(urlEqualTo(CARD_PATH)).willReturn(okJson(cardJson(skillNames))));
    }

    private void agentDown() {
        server.resetMappings();
        server.stubFor(get(urlEqualTo(CARD_PATH)).willReturn(aResponse().withStatus(503)));
    }

    private static List<String> skillNames(AgentCard card) {
        return card.skills().stream().map(AgentSkill::name).toList();
    }

    private static void sleepPast(Duration ttl) throws InterruptedException {
        Thread.sleep(ttl.toMillis() * 3);
    }

    // ------------------------------------------------------------------ G1

    @Nested
    class FirstFetchFailureRecovery {

        @Test
        void failedFirstFetch_isNotCached() {
            agentDown();
            AgentCardCache cache = cache(SHORT_TTL);

            assertTrue(cache.getOrFetch(baseUrl).isEmpty());
            assertTrue(cache.getCached(baseUrl).isEmpty());
            assertEquals(0, cache.size());
        }

        @Test
        void refreshAll_retriesFailedFirstFetch_andCachesCardOnceAgentIsUp() {
            agentDown();
            AgentCardCache cache = cache(SHORT_TTL);
            cache.getOrFetch(baseUrl);

            agentUp("screening");
            int refreshed = cache.refreshAll();

            assertEquals(1, refreshed);
            Optional<AgentCard> cached = cache.getCached(baseUrl);
            assertTrue(cached.isPresent());
            assertEquals(List.of("screening"), skillNames(cached.get()));
        }

        @Test
        void refreshAll_notifiesListenersWithNullPrevious_whenFailedFetchRecovers() {
            agentDown();
            AgentCardCache cache = cache(SHORT_TTL);
            cache.getOrFetch(baseUrl);

            agentUp("screening");
            cache.refreshAll();

            assertEquals(1, events.size());
            ChangeEvent event = events.get(0);
            assertEquals(baseUrl, event.baseUrl());
            assertNull(event.previous());
            assertEquals(List.of("screening"), skillNames(event.updated()));
        }

        @Test
        void refreshAll_whileAgentStillDown_keepsRetryingWithoutNotifying() {
            agentDown();
            AgentCardCache cache = cache(SHORT_TTL);
            cache.getOrFetch(baseUrl);

            assertEquals(0, cache.refreshAll());
            assertEquals(0, cache.refreshAll());
            assertTrue(events.isEmpty());
            // 1 initial attempt + 2 scheduler retries
            server.verify(3, getRequestedFor(urlEqualTo(CARD_PATH)));

            agentUp("screening");
            assertEquals(1, cache.refreshAll());
            assertEquals(1, events.size());
        }

        @Test
        void refreshAll_stopsRetrying_afterRecovery() {
            agentDown();
            AgentCardCache cache = cache(LONG_TTL);
            cache.getOrFetch(baseUrl);

            agentUp("screening");
            cache.refreshAll();
            server.resetRequests();

            // Recovered entry is fresh (long TTL) and no longer on the retry list.
            assertEquals(0, cache.refreshAll());
            server.verify(0, getRequestedFor(urlEqualTo(CARD_PATH)));
            assertEquals(1, events.size());
        }

        @Test
        void getOrFetch_recoveringFailedFetch_alsoNotifiesListeners() {
            agentDown();
            AgentCardCache cache = cache(SHORT_TTL);
            cache.getOrFetch(baseUrl);

            agentUp("screening");
            Optional<AgentCard> card = cache.getOrFetch(baseUrl);

            assertTrue(card.isPresent());
            assertEquals(1, events.size());
            assertNull(events.get(0).previous());

            // Recovered via getOrFetch: the scheduler must not retry or notify again.
            server.resetRequests();
            cache.refreshAll();
            assertEquals(1, events.size());
        }

        @Test
        void successfulFirstFetch_doesNotNotifyListeners() {
            agentUp("screening");
            AgentCardCache cache = cache(SHORT_TTL);

            assertTrue(cache.getOrFetch(baseUrl).isPresent());
            assertTrue(events.isEmpty());
        }

        @Test
        void evictAll_clearsPendingRetries() {
            agentDown();
            AgentCardCache cache = cache(SHORT_TTL);
            cache.getOrFetch(baseUrl);

            cache.evictAll();
            server.resetRequests();
            agentUp("screening");

            assertEquals(0, cache.refreshAll());
            server.verify(0, getRequestedFor(urlEqualTo(CARD_PATH)));
            assertTrue(events.isEmpty());
        }

        @Test
        void retry_reusesAgentRefForAuthHeaders() {
            agentDown();
            List<String> seenRefs = new CopyOnWriteArrayList<>();
            AgentCardCache cache = new AgentCardCache(RestClient.builder().build(), agentRef -> {
                seenRefs.add(String.valueOf(agentRef));
                return Map.of("X-Agent-Ref", String.valueOf(agentRef));
            }, SHORT_TTL);
            cache.getOrFetch(baseUrl, "aml-agent");

            agentUp("screening");
            assertEquals(1, cache.refreshAll());

            assertEquals(List.of("aml-agent", "aml-agent"), seenRefs);
            server.verify(getRequestedFor(urlEqualTo(CARD_PATH))
                    .withHeader("X-Agent-Ref", equalTo("aml-agent")));
        }
    }

    // ------------------------------------------------------------------ G2

    @Nested
    class StaleCardFallback {

        @Test
        void getOrFetch_expiredEntryAndAgentDown_returnsLastKnownGoodCard() throws Exception {
            agentUp("screening");
            AgentCardCache cache = cache(SHORT_TTL);
            AgentCard original = cache.getOrFetch(baseUrl).orElseThrow();

            sleepPast(SHORT_TTL);
            agentDown();
            Optional<AgentCard> result = cache.getOrFetch(baseUrl);

            assertTrue(result.isPresent(), "stale card must be served when re-fetch fails");
            assertEquals(original, result.get());
            assertEquals(original, cache.getCached(baseUrl).orElseThrow());
            assertTrue(events.isEmpty());
        }

        @Test
        void getOrFetch_expiredEntryAndAgentDown_stillRetriesOnNextAccess() throws Exception {
            agentUp("screening");
            AgentCardCache cache = cache(SHORT_TTL);
            cache.getOrFetch(baseUrl);

            sleepPast(SHORT_TTL);
            agentDown();
            cache.getOrFetch(baseUrl);

            agentUp("screening", "pep-check");
            AgentCard updated = cache.getOrFetch(baseUrl).orElseThrow();

            assertEquals(List.of("screening", "pep-check"), skillNames(updated));
            assertEquals(1, events.size());
            assertEquals(List.of("screening"), skillNames(events.get(0).previous()));
        }

        @Test
        void refreshAll_expiredEntryAndAgentDown_keepsStaleEntry() throws Exception {
            agentUp("screening");
            AgentCardCache cache = cache(SHORT_TTL);
            AgentCard original = cache.getOrFetch(baseUrl).orElseThrow();

            sleepPast(SHORT_TTL);
            agentDown();

            assertEquals(0, cache.refreshAll());
            assertEquals(original, cache.getCached(baseUrl).orElseThrow());
            assertTrue(events.isEmpty());
        }

        @Test
        void outageOnCachedEntry_thenSameCard_doesNotNotify() throws Exception {
            agentUp("screening");
            AgentCardCache cache = cache(SHORT_TTL);
            cache.getOrFetch(baseUrl);

            sleepPast(SHORT_TTL);
            agentDown();
            cache.refreshAll();

            agentUp("screening");
            assertEquals(1, cache.refreshAll());
            assertTrue(events.isEmpty(), "an outage on a cached entry must not look like a change");
        }
    }

    // ------------------------------------------------------------------ change detection

    @Nested
    class ChangeDetection {

        @Test
        void refreshAll_changedSkills_notifiesWithPreviousAndUpdated() throws Exception {
            agentUp("screening");
            AgentCardCache cache = cache(SHORT_TTL);
            cache.getOrFetch(baseUrl);

            sleepPast(SHORT_TTL);
            agentUp("screening", "pep-check");
            assertEquals(1, cache.refreshAll());

            assertEquals(1, events.size());
            assertEquals(List.of("screening"), skillNames(events.get(0).previous()));
            assertEquals(List.of("screening", "pep-check"), skillNames(events.get(0).updated()));
            assertEquals(List.of("screening", "pep-check"),
                    skillNames(cache.getCached(baseUrl).orElseThrow()));
        }

        @Test
        void refreshAll_unchangedCard_doesNotNotify() throws Exception {
            agentUp("screening");
            AgentCardCache cache = cache(SHORT_TTL);
            cache.getOrFetch(baseUrl);

            sleepPast(SHORT_TTL);
            assertEquals(1, cache.refreshAll());
            assertTrue(events.isEmpty());
        }

        @Test
        void refreshAll_freshEntry_isNotRefetched() {
            agentUp("screening");
            AgentCardCache cache = cache(LONG_TTL);
            cache.getOrFetch(baseUrl);

            agentUp("screening", "pep-check");
            assertEquals(0, cache.refreshAll());

            server.verify(1, getRequestedFor(urlEqualTo(CARD_PATH)));
            assertEquals(List.of("screening"), skillNames(cache.getCached(baseUrl).orElseThrow()));
            assertTrue(events.isEmpty());
        }

        @Test
        void failingListener_doesNotBreakCachingOrOtherListeners() throws Exception {
            agentUp("screening");
            AgentCardCache cache = new AgentCardCache(RestClient.builder().build(), agentRef -> Map.of(), SHORT_TTL);
            cache.addChangeListener((url, previous, updated) -> {
                throw new IllegalStateException("boom");
            });
            cache.addChangeListener((url, previous, updated) -> events.add(new ChangeEvent(url, previous, updated)));
            cache.getOrFetch(baseUrl);

            sleepPast(SHORT_TTL);
            agentUp("pep-check");

            assertEquals(1, cache.refreshAll());
            assertEquals(1, events.size());
            assertEquals(List.of("pep-check"), skillNames(cache.getCached(baseUrl).orElseThrow()));
        }
    }
}
