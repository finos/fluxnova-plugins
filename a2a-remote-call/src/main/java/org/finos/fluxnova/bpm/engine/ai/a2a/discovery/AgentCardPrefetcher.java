package org.finos.fluxnova.bpm.engine.ai.a2a.discovery;

/**
 * Requests that a remote agent's card be fetched in the background, so it is in the
 * {@link AgentCardCache} before an orchestration turn needs it. Never blocks the caller.
 */
@FunctionalInterface
public interface AgentCardPrefetcher {

    /** A prefetcher that does nothing. */
    AgentCardPrefetcher NONE = (invocationUrl, agentRef) -> { };

    /**
     * @param invocationUrl the resolved (non-EL) agent invocation URL; the card base URL is
     *                      derived from it with {@link AgentCardUrls#cardBaseUrl(String)}
     * @param agentRef      the resolved auth reference; may be {@code null}
     */
    void prefetch(String invocationUrl, String agentRef);
}
