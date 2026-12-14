package org.finos.fluxnova.bpm.engine.shared.agent;

/**
 * Names of the execution-local variables that form the contract between the agentic
 * subprocess and the BPMN activities it starts as tools.
 *
 * <p>When the orchestrator starts a tool activity via
 * {@code RuntimeService#triggerAdHocActivities}, it sets {@link #TOOL_CALL_ID} and, if the
 * LLM supplied any, {@link #TOOL_ARGUMENTS} as local variables of the new child execution.
 * The activity runs as normal BPMN. When it ends, the orchestrator's completion listener
 * reads {@link #TOOL_CALL_ID} to correlate the result and {@link #TOOL_ERROR} to tell a
 * failed tool call from a successful one.
 *
 * <p>An activity behaviour that wants to report a failure to the LLM, instead of raising an
 * incident or a BPMN error, sets {@link #TOOL_ERROR} as a local variable and completes
 * normally.
 */
public final class AgentToolVariables {

    /** Correlation id of the LLM tool call that started the activity (String). */
    public static final String TOOL_CALL_ID = "_agentToolCallId";

    /**
     * Raw JSON arguments the LLM supplied for the tool call (String). Absent when the
     * LLM supplied no arguments.
     */
    public static final String TOOL_ARGUMENTS = "_agentToolArguments";

    /**
     * Error message reported by the tool activity (String). When present at activity end,
     * the tool call is reported to the LLM as failed with this message.
     */
    public static final String TOOL_ERROR = "_agentToolError";

    private AgentToolVariables() {
    }
}
