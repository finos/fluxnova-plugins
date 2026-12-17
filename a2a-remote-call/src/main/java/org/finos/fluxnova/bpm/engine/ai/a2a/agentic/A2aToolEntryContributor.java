package org.finos.fluxnova.bpm.engine.ai.a2a.agentic;

import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardCache;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardPrefetcher;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardUrls;
import org.finos.fluxnova.bpm.engine.ai.a2a.engine.A2aRemoteCallParseListener;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aRemoteCallConfig;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.AgentToolEntryContributor;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolEntry;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;

import java.util.Optional;

/**
 * Describes {@code a2a-remote} tool activities to the LLM: name and description from the
 * BPMN config and the agent card, and a {@code prompt} argument.
 *
 * <p>Only the {@link AgentCardCache} is read: no network I/O happens while the catalogue is
 * built. A card that is not cached yet is requested from the {@link AgentCardPrefetcher}
 * and the BPMN name and documentation are used until it arrives; its arrival invalidates the
 * cached catalogue. Tools whose URL or auth reference is an expression are described from
 * BPMN here and completed per turn by {@link A2aToolCatalogueEnricher}.
 */
public class A2aToolEntryContributor implements AgentToolEntryContributor {

    private final AgentCardCache agentCardCache;
    private final AgentCardPrefetcher cardPrefetcher;

    public A2aToolEntryContributor(AgentCardCache agentCardCache, AgentCardPrefetcher cardPrefetcher) {
        this.agentCardCache = agentCardCache;
        this.cardPrefetcher = cardPrefetcher;
    }

    @Override
    public Optional<AgentToolEntry> contribute(ActivityImpl activity, AgentToolEntry defaultEntry) {
        if (!(activity.getProperty(A2aRemoteCallParseListener.CONFIG_PROPERTY_KEY) instanceof A2aRemoteCallConfig config)) {
            return Optional.empty();
        }
        Optional<AgentCard> card = cachedCardForLiteralUrl(config);
        return Optional.of(defaultEntry
                .withNameAndDescription(
                        RemoteAgentDescriptions.resolveName(config, activity, card),
                        RemoteAgentDescriptions.resolveDescription(config, activity, card))
                .withInputSchema(RemoteAgentDescriptions.PROMPT_INPUT_SCHEMA));
    }

    private Optional<AgentCard> cachedCardForLiteralUrl(A2aRemoteCallConfig config) {
        if (AgentCardUrls.isExpression(config.url()) || AgentCardUrls.isExpression(config.agentRef())) {
            return Optional.empty();
        }
        String baseUrl = AgentCardUrls.cardBaseUrl(config.url());
        if (baseUrl == null) {
            return Optional.empty();
        }
        Optional<AgentCard> card = agentCardCache.getCached(baseUrl);
        if (card.isEmpty()) {
            cardPrefetcher.prefetch(config.url(), config.agentRef());
        }
        return card;
    }
}
