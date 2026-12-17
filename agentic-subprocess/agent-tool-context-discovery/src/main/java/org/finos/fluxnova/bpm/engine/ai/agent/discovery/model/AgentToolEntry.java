package org.finos.fluxnova.bpm.engine.ai.agent.discovery.model;

import java.util.Set;

/**
 * Describes a single tool available within a BPMN scope.
 *
 * <p>{@code reads} and {@code writes} are sets of process variable names that the
 * tool's activity is expected to consume and produce respectively, derived from the
 * activity's input/output mappings. They are informational hints and do not enforce
 * any runtime behaviour.
 *
 * @param elementId   the id of the BPMN activity that backs this tool
 * @param name        the human-readable name of the activity; may be {@code null} if
 *                    no name is set on the BPMN element
 * @param description documentation text for the activity; may be {@code null}
 * @param reads       process variable names read as inputs by this tool; never
 *                    {@code null}, but may be empty
 * @param writes      process variable names written as outputs by this tool; never
 *                    {@code null}, but may be empty
 * @param inputSchema JSON schema of the arguments the LLM may pass when calling the tool;
 *                    {@code null} means the tool takes no arguments. The arguments the LLM
 *                    sends are handed to the activity as the
 *                    {@code AgentToolVariables#TOOL_ARGUMENTS} local variable.
 */
public record AgentToolEntry(
    String elementId,
    String name,
    String description,
    Set<String> reads,
    Set<String> writes,
    String inputSchema
) {

    /** Creates an entry for a tool that takes no arguments. */
    public AgentToolEntry(String elementId, String name, String description,
                          Set<String> reads, Set<String> writes) {
        this(elementId, name, description, reads, writes, null);
    }

    /** Returns a copy of this entry with a different name and description. */
    public AgentToolEntry withNameAndDescription(String newName, String newDescription) {
        return new AgentToolEntry(elementId, newName, newDescription, reads, writes, inputSchema);
    }

    /** Returns a copy of this entry with a different input schema. */
    public AgentToolEntry withInputSchema(String newInputSchema) {
        return new AgentToolEntry(elementId, name, description, reads, writes, newInputSchema);
    }
}
