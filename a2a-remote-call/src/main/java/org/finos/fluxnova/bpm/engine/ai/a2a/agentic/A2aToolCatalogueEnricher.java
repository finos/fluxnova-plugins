package org.finos.fluxnova.bpm.engine.ai.a2a.agentic;

import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardCache;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardPrefetcher;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardUrls;
import org.finos.fluxnova.bpm.engine.ai.a2a.engine.A2aRemoteCallParseListener;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aRemoteCallConfig;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolCatalogue;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolEntry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.runtime.AgentToolCatalogueEnricher;
import org.finos.fluxnova.bpm.engine.delegate.VariableScope;
import org.finos.fluxnova.bpm.engine.impl.context.Context;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * Completes the description of {@code a2a-remote} tools whose URL or auth reference is an
 * EL expression (for example {@code ${amlAgentUrl}}, set per environment), once per
 * orchestration turn.
 *
 * <p>The expression is resolved against the agentic scope execution and the agent card is
 * looked up in the {@link AgentCardCache} under the resolved URL; only the cache is read, so
 * no network I/O happens inside the orchestration transaction. A card that is not cached yet
 * is requested from the {@link AgentCardPrefetcher} and the BPMN name and documentation are
 * kept for that turn; the next turn uses the card. The cached catalogue is never modified.
 */
public class A2aToolCatalogueEnricher implements AgentToolCatalogueEnricher {

    private static final Logger LOG = LoggerFactory.getLogger(A2aToolCatalogueEnricher.class);

    private final AgentCardCache agentCardCache;
    private final AgentCardPrefetcher cardPrefetcher;

    public A2aToolCatalogueEnricher(AgentCardCache agentCardCache, AgentCardPrefetcher cardPrefetcher) {
        this.agentCardCache = agentCardCache;
        this.cardPrefetcher = cardPrefetcher;
    }

    @Override
    public AgentToolCatalogue enrich(AgentToolCatalogue catalogue, ExecutionEntity scopeExecution) {
        return enrich(catalogue,
                elementId -> scopeExecution.getProcessDefinition().findActivity(elementId),
                value -> resolveExpression(value, scopeExecution));
    }

    /**
     * @param activityLookup     finds the BPMN activity for a tool element id, or returns null
     * @param expressionResolver resolves an EL expression; plain values are not passed in
     */
    AgentToolCatalogue enrich(AgentToolCatalogue catalogue,
                              Function<String, ActivityImpl> activityLookup,
                              UnaryOperator<String> expressionResolver) {
        if (catalogue == null || catalogue.tools().isEmpty()) {
            return catalogue;
        }
        List<AgentToolEntry> tools = new ArrayList<>(catalogue.tools().size());
        boolean changed = false;
        for (AgentToolEntry entry : catalogue.tools()) {
            AgentToolEntry enriched = enrichEntry(entry, activityLookup, expressionResolver);
            changed |= enriched != entry;
            tools.add(enriched);
        }
        return changed
                ? new AgentToolCatalogue(catalogue.processDefinitionId(), catalogue.elementId(), List.copyOf(tools))
                : catalogue;
    }

    private AgentToolEntry enrichEntry(AgentToolEntry entry,
                                       Function<String, ActivityImpl> activityLookup,
                                       UnaryOperator<String> expressionResolver) {
        ActivityImpl activity = activityLookup.apply(entry.elementId());
        if (activity == null
                || !(activity.getProperty(A2aRemoteCallParseListener.CONFIG_PROPERTY_KEY) instanceof A2aRemoteCallConfig config)) {
            return entry;
        }
        if (!AgentCardUrls.isExpression(config.url()) && !AgentCardUrls.isExpression(config.agentRef())) {
            // Literal URL: already described when the catalogue was built.
            return entry;
        }
        String resolvedUrl;
        String resolvedAgentRef;
        try {
            resolvedUrl = resolve(config.url(), expressionResolver);
            resolvedAgentRef = resolve(config.agentRef(), expressionResolver);
        } catch (RuntimeException e) {
            LOG.debug("A2A - Could not resolve remote agent URL '{}' for tool '{}': {}",
                    config.url(), entry.elementId(), e.getMessage());
            return entry;
        }
        String baseUrl = AgentCardUrls.cardBaseUrl(resolvedUrl);
        if (baseUrl == null || AgentCardUrls.isExpression(baseUrl)) {
            return entry;
        }
        Optional<AgentCard> card = agentCardCache.getCached(baseUrl);
        if (card.isEmpty()) {
            cardPrefetcher.prefetch(resolvedUrl, resolvedAgentRef);
            return entry;
        }
        String name = RemoteAgentDescriptions.resolveName(config, activity, card);
        String description = RemoteAgentDescriptions.resolveDescription(config, activity, card);
        if (Objects.equals(name, entry.name()) && Objects.equals(description, entry.description())) {
            return entry;
        }
        return entry.withNameAndDescription(name, description);
    }

    private static String resolve(String value, UnaryOperator<String> expressionResolver) {
        if (value == null || !AgentCardUrls.isExpression(value)) {
            return value;
        }
        return expressionResolver.apply(value);
    }

    private static String resolveExpression(String value, VariableScope scope) {
        Object resolved = Context.getProcessEngineConfiguration().getExpressionManager()
                .createExpression(value).getValue(scope);
        return resolved == null ? null : resolved.toString();
    }
}
