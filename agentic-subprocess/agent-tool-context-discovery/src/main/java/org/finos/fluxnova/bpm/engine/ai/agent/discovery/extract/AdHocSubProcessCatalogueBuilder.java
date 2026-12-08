package org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract;

import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardCache;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aRemoteCallConfig;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolCatalogue;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolEntry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolType;
import org.finos.fluxnova.bpm.engine.impl.bpmn.behavior.AdHocSubProcessValidationHelper;
import org.finos.fluxnova.bpm.engine.impl.core.variable.mapping.IoMapping;
import org.finos.fluxnova.bpm.engine.impl.core.variable.mapping.IoParameter;
import org.finos.fluxnova.bpm.engine.impl.core.variable.mapping.value.ListValueProvider;
import org.finos.fluxnova.bpm.engine.impl.core.variable.mapping.value.MapValueProvider;
import org.finos.fluxnova.bpm.engine.impl.core.variable.mapping.value.ParameterValueProvider;
import org.finos.fluxnova.bpm.engine.impl.el.ElValueProvider;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;
import org.finos.fluxnova.bpm.engine.impl.scripting.ScriptValueProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class AdHocSubProcessCatalogueBuilder implements AgentToolCatalogueBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(AdHocSubProcessCatalogueBuilder.class);

    private static final Pattern SIMPLE_EL =
            Pattern.compile("^\\s*\\$\\{\\s*([a-zA-Z_]\\w*)(?:\\.[a-zA-Z_]\\w*)*\\s*\\}\\s*$");

    private static final String A2A_CONFIG_PROPERTY_KEY = RemoteAgentDescriptions.A2A_CONFIG_PROPERTY_KEY;

    private final AgentCardCache agentCardCache;

    public AdHocSubProcessCatalogueBuilder(AgentCardCache agentCardCache) {
        this.agentCardCache = agentCardCache;
    }

    /** Backward-compatible constructor (no agent card enrichment). */
    public AdHocSubProcessCatalogueBuilder() {
        this(null);
    }

    @Override
    public AgentToolCatalogue build(ActivityImpl scope) {
        List<AgentToolEntry> tools = scope.getActivities().stream()
                .filter(a -> AdHocSubProcessValidationHelper
                        .isStartableActivityInAdHocScope(scope, a))
                .map(this::buildToolEntry)
                .toList();

        return new AgentToolCatalogue(
                scope.getProcessDefinition().getId(),
                scope.getId(),
                tools);
    }

    private AgentToolEntry buildToolEntry(ActivityImpl activity) {
        A2aRemoteCallConfig a2aConfig = (A2aRemoteCallConfig) activity.getProperty(A2A_CONFIG_PROPERTY_KEY);

        if (a2aConfig != null) {
            // Fetch the card once per tool; a failed fetch costs up to the HTTP timeouts.
            Optional<AgentCard> card = fetchAgentCard(a2aConfig);
            String name = RemoteAgentDescriptions.resolveName(a2aConfig, activity, card);
            String description = RemoteAgentDescriptions.resolveDescription(a2aConfig, activity, card);
            return new AgentToolEntry(
                    activity.getId(),
                    name,
                    description,
                    extractReads(activity),
                    extractWrites(activity),
                    AgentToolType.REMOTE_AGENT);
        }

        return new AgentToolEntry(
                activity.getId(),
                (String) activity.getProperty("name"),
                extractDocumentation(activity),
                extractReads(activity),
                extractWrites(activity),
                AgentToolType.BPMN_ACTIVITY);
    }

    /**
     * Attempts to fetch the agent card for a remote A2A agent with a literal URL.
     * Returns empty if no {@link AgentCardCache} is available or the URL or agentRef is an
     * EL expression; those are resolved per orchestration turn by
     * {@code RemoteAgentToolEnricher}, which has an execution to evaluate against.
     */
    private Optional<AgentCard> fetchAgentCard(A2aRemoteCallConfig config) {
        if (agentCardCache == null || config.url() == null) {
            return Optional.empty();
        }
        if (RemoteAgentDescriptions.isExpression(config.url())
                || RemoteAgentDescriptions.isExpression(config.agentRef())) {
            LOG.debug("Deferring agent card fetch for EL expression URL '{}' to orchestration time",
                    config.url());
            return Optional.empty();
        }
        return RemoteAgentDescriptions.fetchCard(agentCardCache, config.url(), config.agentRef());
    }

    private String extractDocumentation(ActivityImpl activity) {
        return RemoteAgentDescriptions.documentation(activity);
    }

    private Set<String> extractReads(ActivityImpl activity) {
        IoMapping mapping = activity.getIoMapping();
        if (mapping == null) return Set.of();
        return mapping.getInputParameters().stream()
                .flatMap(p -> extractReadsFromValueProvider(p.getValueProvider()).stream())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private Set<String> extractWrites(ActivityImpl activity) {
        IoMapping mapping = activity.getIoMapping();
        if (mapping == null) return Set.of();
        return mapping.getOutputParameters().stream()
                .map(IoParameter::getName)
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    static Optional<String> scopeReadFor(String expression) {
        if (expression == null)
            return Optional.empty();
        Matcher matcher = SIMPLE_EL.matcher(expression);
        return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    static Set<String> extractReadsFromValueProvider(ParameterValueProvider provider) {
        if (provider instanceof ScriptValueProvider) {
            return Set.of();
        }
        if (provider instanceof ListValueProvider listValueProvider) {
            return listValueProvider.getProviderList().stream()
                    .flatMap(p -> extractReadsFromValueProvider(p).stream())
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        }
        if (provider instanceof MapValueProvider mapValueProvider) {
            return mapValueProvider.getProviderMap().values().stream()
                    .flatMap(p -> extractReadsFromValueProvider(p).stream())
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        }
        if (provider instanceof ElValueProvider elValueProvider) {
            return scopeReadFor(elValueProvider.getExpression().getExpressionText())
                    .map(Set::of).orElse(Set.of());
        }
        return Set.of();
    }
}
