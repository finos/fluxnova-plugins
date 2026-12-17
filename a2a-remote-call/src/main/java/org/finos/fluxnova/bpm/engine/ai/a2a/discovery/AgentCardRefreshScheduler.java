package org.finos.fluxnova.bpm.engine.ai.a2a.discovery;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Keeps the {@link AgentCardCache} warm in the background.
 *
 * <ul>
 *   <li>Every {@code refreshInterval}, re-fetches expired cards and retries cards whose
 *       earlier fetches failed ({@link AgentCardCache#refreshAll()}).</li>
 *   <li>As an {@link AgentCardPrefetcher}, fetches a card that is not cached yet as soon as
 *       it is requested, for example when a process with an agent tool is deployed or when
 *       an orchestration turn resolves an EL agent URL for the first time.</li>
 * </ul>
 *
 * <p>Uses its own single daemon thread rather than Spring's {@code @Scheduled}, so adding
 * this module does not enable scheduling in the application context. Agent card fetches
 * therefore never run inside an engine transaction.
 */
public class AgentCardRefreshScheduler implements AgentCardPrefetcher, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(AgentCardRefreshScheduler.class);

    private final AgentCardCache agentCardCache;
    private final Duration refreshInterval;
    private final ScheduledExecutorService executor;
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    public AgentCardRefreshScheduler(AgentCardCache agentCardCache, Duration refreshInterval) {
        this.agentCardCache = agentCardCache;
        this.refreshInterval = refreshInterval;
        this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "a2a-agent-card-refresh");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Starts the periodic refresh. */
    public void start() {
        long intervalMillis = Math.max(1000L, refreshInterval.toMillis());
        executor.scheduleWithFixedDelay(this::refreshAgentCards, intervalMillis, intervalMillis,
                TimeUnit.MILLISECONDS);
        LOG.debug("A2A - Agent card refresh scheduled every {}", refreshInterval);
    }

    /**
     * Triggers a background refresh of all stale and pending agent card entries.
     * Runs with a fixed delay (not fixed rate) to prevent overlap.
     */
    public void refreshAgentCards() {
        LOG.debug("Scheduled agent card refresh starting");
        try {
            int refreshed = agentCardCache.refreshAll();
            LOG.debug("Scheduled agent card refresh completed, refreshed {} entries", refreshed);
        } catch (Exception e) {
            LOG.warn("Scheduled agent card refresh failed: {}", e.getMessage(), e);
        }
    }

    @Override
    public void prefetch(String invocationUrl, String agentRef) {
        String baseUrl = AgentCardUrls.cardBaseUrl(invocationUrl);
        if (baseUrl == null || AgentCardUrls.isExpression(baseUrl)
                || agentCardCache.getCached(baseUrl).isPresent()) {
            return;
        }
        // Registered first, so a failed fetch is retried by refreshAll() and the first
        // successful fetch notifies listeners (which rebuild cached tool catalogues).
        agentCardCache.registerPending(baseUrl, agentRef);
        if (!inFlight.add(baseUrl)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    agentCardCache.getOrFetch(baseUrl, agentRef);
                } finally {
                    inFlight.remove(baseUrl);
                }
            });
        } catch (RejectedExecutionException e) {
            inFlight.remove(baseUrl);
            LOG.debug("A2A - Agent card prefetch for '{}' skipped, scheduler is shut down", baseUrl);
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
