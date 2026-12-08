package org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract;

import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardCache;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aRemoteCallConfig;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentSkill;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;

import java.util.List;
import java.util.Optional;

/**
 * Shared logic for describing a remote A2A agent as an LLM tool: resolving its name and
 * description from BPMN config, agent card and documentation, and formatting the card's
 * skills. Used both at catalogue build time (literal URLs) and per orchestration turn
 * (EL URLs, see {@code RemoteAgentToolEnricher}).
 */
public final class RemoteAgentDescriptions {

    /** Activity property under which the parse listener stores the {@link A2aRemoteCallConfig}. */
    public static final String A2A_CONFIG_PROPERTY_KEY = "a2aRemoteCallConfig";

    /**
     * Trailing path segments that identify an A2A JSON-RPC task endpoint rather than the
     * agent base URL. The agent card lives under the base URL.
     */
    private static final List<String> TASK_ENDPOINT_SUFFIXES = List.of("/tasks/sendSubscribe", "/tasks/send");

    private RemoteAgentDescriptions() {
    }

    /** @return whether the value contains an EL expression that must be resolved at runtime */
    public static boolean isExpression(String value) {
        return value != null && (value.contains("${") || value.contains("#{"));
    }

    /**
     * Derives the base URL under which the agent card is published
     * ({@code <base>/.well-known/agent-card.json}) from the configured invocation URL.
     * Strips a trailing slash and a trailing A2A task endpoint segment such as
     * {@code /tasks/send}; other URLs are returned unchanged.
     *
     * @param invocationUrl the resolved (non-EL) agent URL from the BPMN config
     * @return the agent card base URL, or {@code null} if the input is null or blank
     */
    public static String cardBaseUrl(String invocationUrl) {
        if (invocationUrl == null || invocationUrl.isBlank()) {
            return null;
        }
        String url = stripTrailingSlash(invocationUrl.trim());
        for (String suffix : TASK_ENDPOINT_SUFFIXES) {
            if (url.endsWith(suffix)) {
                return stripTrailingSlash(url.substring(0, url.length() - suffix.length()));
            }
        }
        return url;
    }

    /**
     * Fetches the agent card for an already-resolved invocation URL.
     *
     * @return the card, or empty if no cache is available, the URL is blank or still an
     *         expression, or the card could not be fetched
     */
    public static Optional<AgentCard> fetchCard(AgentCardCache cache, String resolvedUrl, String agentRef) {
        if (cache == null || isExpression(resolvedUrl)) {
            return Optional.empty();
        }
        String base = cardBaseUrl(resolvedUrl);
        return base == null ? Optional.empty() : cache.getOrFetch(base, agentRef);
    }

    /** Config name wins, then agent card name, then the BPMN activity name. */
    public static String resolveName(A2aRemoteCallConfig config, ActivityImpl activity, Optional<AgentCard> card) {
        String configName = config.name();
        if (configName != null && !configName.isBlank()) {
            return configName;
        }
        if (card.isPresent() && card.get().name() != null && !card.get().name().isBlank()) {
            return card.get().name();
        }
        return (String) activity.getProperty("name");
    }

    /**
     * Base description (config, then agent card, then BPMN documentation) followed by
     * the agent card's skills block, if any.
     */
    public static String resolveDescription(A2aRemoteCallConfig config, ActivityImpl activity,
                                            Optional<AgentCard> card) {
        String baseDescription = config.description();
        if (baseDescription == null || baseDescription.isBlank()) {
            if (card.isPresent() && card.get().description() != null
                    && !card.get().description().isBlank()) {
                baseDescription = card.get().description();
            } else {
                baseDescription = documentation(activity);
            }
        }

        // Skills supplement whatever base description was chosen so the LLM can make
        // capability-based agent-selection decisions.
        String skillsText = card.map(c -> formatSkills(c.skills())).orElse(null);
        if (skillsText == null || skillsText.isBlank()) {
            return baseDescription;
        }
        if (baseDescription == null || baseDescription.isBlank()) {
            return skillsText;
        }
        return baseDescription.trim() + "\n" + skillsText;
    }

    /** @return the stripped BPMN documentation, or {@code null} if absent or blank */
    public static String documentation(ActivityImpl activity) {
        String doc = (String) activity.getProperty("documentation");
        return (doc == null || doc.isBlank()) ? null : doc.strip();
    }

    /**
     * Formats skills into a compact block for the tool description.
     * Returns {@code null} if there are no usable skills.
     */
    static String formatSkills(List<AgentSkill> skills) {
        if (skills == null || skills.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder("Skills:");
        for (AgentSkill skill : skills) {
            String name = skill.name();
            String description = skill.description();
            boolean hasName = name != null && !name.isBlank();
            boolean hasDescription = description != null && !description.isBlank();
            if (!hasName && !hasDescription) {
                continue;
            }
            sb.append("\n  - ");
            if (hasName) {
                sb.append(name.trim());
                if (hasDescription) {
                    sb.append(": ").append(description.trim());
                }
            } else {
                sb.append(description.trim());
            }
        }
        // If every skill was blank, the header is meaningless.
        return sb.indexOf("\n") == -1 ? null : sb.toString();
    }

    private static String stripTrailingSlash(String url) {
        String result = url;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
