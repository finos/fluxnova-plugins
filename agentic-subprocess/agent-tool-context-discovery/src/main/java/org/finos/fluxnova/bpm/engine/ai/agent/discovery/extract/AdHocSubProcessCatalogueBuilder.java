package org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract;

import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolCatalogue;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolEntry;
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

    private final List<AgentToolEntryContributor> contributors;

    /**
     * @param contributors consulted in order for each tool activity; the first one that
     *                     returns an entry wins. May be empty.
     */
    public AdHocSubProcessCatalogueBuilder(List<AgentToolEntryContributor> contributors) {
        this.contributors = List.copyOf(contributors);
    }

    /** Creates a builder that describes every tool from its BPMN activity only. */
    public AdHocSubProcessCatalogueBuilder() {
        this(List.of());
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
        AgentToolEntry defaultEntry = new AgentToolEntry(
                activity.getId(),
                (String) activity.getProperty("name"),
                extractDocumentation(activity),
                extractReads(activity),
                extractWrites(activity));

        for (AgentToolEntryContributor contributor : contributors) {
            Optional<AgentToolEntry> contributed = contributor.contribute(activity, defaultEntry);
            if (contributed.isPresent()) {
                LOG.debug("Tool '{}' described by contributor {}",
                        activity.getId(), contributor.getClass().getName());
                return contributed.get();
            }
        }
        return defaultEntry;
    }

    private String extractDocumentation(ActivityImpl activity) {
        String doc = (String) activity.getProperty("documentation");
        return (doc == null || doc.isBlank()) ? null : doc.strip();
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
