package org.finos.fluxnova.bpm.engine.ai.a2a.agentic;

import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aRemoteCallConfig;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentSkill;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;

import java.util.List;
import java.util.Optional;

/**
 * Describes a remote A2A agent as an LLM tool: resolves its name and description from the
 * BPMN config, the agent card and the activity documentation, and formats the card's skills.
 * Used at catalogue build time (literal URLs) and per orchestration turn (EL URLs).
 */
public final class RemoteAgentDescriptions {

    /** Input schema of a remote agent tool: the LLM sends the message as {@code prompt}. */
    public static final String PROMPT_INPUT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{\"prompt\":{\"type\":\"string\","
                    + "\"description\":\"The message to send to the remote agent\"}},\"required\":[\"prompt\"]}";

    private RemoteAgentDescriptions() {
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
}
