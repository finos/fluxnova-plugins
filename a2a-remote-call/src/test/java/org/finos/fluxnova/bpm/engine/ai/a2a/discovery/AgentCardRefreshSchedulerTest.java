package org.finos.fluxnova.bpm.engine.ai.a2a.discovery;

import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.*;

class AgentCardRefreshSchedulerTest {

    private final AgentCardCache cache = mock(AgentCardCache.class);
    private final AgentCardRefreshScheduler scheduler = new AgentCardRefreshScheduler(cache, Duration.ofMinutes(5));

    @AfterEach
    void close() {
        scheduler.close();
    }

    @Test
    void prefetch_registersPendingAndFetchesCardBaseUrlInBackground() {
        when(cache.getCached("http://host/agent")).thenReturn(Optional.empty());

        scheduler.prefetch("http://host/agent/tasks/send", "aml-agent");

        verify(cache).registerPending("http://host/agent", "aml-agent");
        verify(cache, timeout(2000)).getOrFetch("http://host/agent", "aml-agent");
    }

    @Test
    void prefetch_skipsCardsAlreadyCached() {
        when(cache.getCached("http://host/agent"))
                .thenReturn(Optional.of(new AgentCard("a", "d", null, "0.3.0", List.of())));

        scheduler.prefetch("http://host/agent", null);

        verify(cache, never()).registerPending(any(), any());
        verify(cache, after(200).never()).getOrFetch(any(), any());
    }

    @Test
    void prefetch_ignoresUnresolvedExpressionsAndBlankUrls() {
        scheduler.prefetch("${amlAgentUrl}", null);
        scheduler.prefetch(" ", null);
        scheduler.prefetch(null, null);

        verifyNoInteractions(cache);
    }

    @Test
    void refreshAgentCards_delegatesToCache() {
        scheduler.refreshAgentCards();

        verify(cache).refreshAll();
    }
}
