package org.finos.fluxnova.bpm.engine.ai.agent.discovery.runtime;

import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardCache;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aRemoteCallConfig;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.RemoteAgentDescriptions;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolCatalogue;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolEntry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolType;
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
 * Enriches remote-agent tools whose URL (or agentRef) is an EL expression with their
 * agent card name, description and skills, once per orchestration turn.
 *
 * <p>The cached {@link AgentToolCatalogue} is built per process definition, so it cannot
 * hold values that depend on an execution. EL URLs such as {@code ${amlAgentUrl}} are
 * therefore resolved here, against the scope execution, using the same resolution the
 * orchestrator applies when it invokes the agent. The agent card is looked up in the
 * {@link AgentCardCache} keyed by the resolved URL, so refresh, change detection and
 * failure recovery apply exactly as for literal URLs, and every turn sees the current
 * card without any catalogue invalidation.
 *
 * <p>The cached catalogue is never modified: a new catalogue is returned when at least
 * one entry changed. Tools with literal URLs were already enriched at build time and are
 * left untouched. Resolution failures keep the original entry and are logged.
 */
public class RemoteAgentToolEnricher {

    private static final Logger LOG = LoggerFactory.getLogger(RemoteAgentToolEnricher.class);

    private final AgentCardCache agentCardCache;

    public RemoteAgentToolEnricher(AgentCardCache agentCardCache) {
        this.agentCardCache = agentCardCache;
    }

    /**
     * @param catalogue        the (cached, shared) catalogue resolved for this turn
     * @param activityLookup   finds the BPMN activity for a tool element id, or returns null
     * @param expressionResolver resolves an EL expression against the scope execution; plain
     *                         values must be returned unchanged
     * @return the catalogue to use for this turn; the same instance if nothing changed
     */
    public AgentToolCatalogue enrich(AgentToolCatalogue catalogue,
                                     Function<String, ActivityImpl> activityLookup,
                                     UnaryOperator<String> expressionResolver) {
        if (agentCardCache == null || catalogue == null || catalogue.tools().isEmpty()) {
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
        if (entry.type() != AgentToolType.REMOTE_AGENT) {
            return entry;
        }
        ActivityImpl activity = activityLookup.apply(entry.elementId());
        if (activity == null) {
            return entry;
        }
        Object property = activity.getProperty(RemoteAgentDescriptions.A2A_CONFIG_PROPERTY_KEY);
        if (!(property instanceof A2aRemoteCallConfig config)) {
            return entry;
        }
        if (!RemoteAgentDescriptions.isExpression(config.url())
                && !RemoteAgentDescriptions.isExpression(config.agentRef())) {
            // Literal URL: already enriched when the catalogue was built.
            return entry;
        }

        String resolvedUrl;
        String resolvedAgentRef;
        try {
            resolvedUrl = resolve(config.url(), expressionResolver);
            resolvedAgentRef = resolve(config.agentRef(), expressionResolver);
        } catch (RuntimeException e) {
            LOG.debug("Could not resolve remote agent URL '{}' for tool '{}': {}",
                    config.url(), entry.elementId(), e.getMessage());
            return entry;
        }
        if (resolvedUrl == null || resolvedUrl.isBlank()) {
            LOG.debug("Remote agent URL '{}' for tool '{}' resolved to blank, skipping agent card",
                    config.url(), entry.elementId());
            return entry;
        }

        Optional<AgentCard> card = RemoteAgentDescriptions.fetchCard(agentCardCache, resolvedUrl, resolvedAgentRef);
        if (card.isEmpty()) {
            return entry;
        }

        String name = RemoteAgentDescriptions.resolveName(config, activity, card);
        String description = RemoteAgentDescriptions.resolveDescription(config, activity, card);
        if (Objects.equals(name, entry.name()) && Objects.equals(description, entry.description())) {
            return entry;
        }
        return new AgentToolEntry(entry.elementId(), name, description,
                entry.reads(), entry.writes(), entry.type());
    }

    private static String resolve(String value, UnaryOperator<String> expressionResolver) {
        if (value == null || !RemoteAgentDescriptions.isExpression(value)) {
            return value;
        }
        return expressionResolver.apply(value);
    }
}
