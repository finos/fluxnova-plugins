package org.finos.fluxnova.bpm.engine.ai.a2a.model;

/**
 * Configuration for an A2A remote call service task.
 * Extracted from {@code <a2a-remote:config>} extension element.
 *
 * @param url            the remote agent URL (may be an EL expression)
 * @param prompt         the prompt instruction (may be an EL expression); nullable for agentic mode,
 *                       where the LLM supplies the prompt as a tool argument
 * @param name           a human-readable name for the remote call
 * @param description    a description of what the remote call does
 * @param agentRef       optional reference to a named agent auth config (nullable)
 * @param timeout        optional call timeout in milliseconds (nullable, uses global default when null)
 * @param resultVariable optional name of the variable that receives the agent's response text;
 *                       {@code null} means the default {@code <activityId>Result}
 */
public record A2aRemoteCallConfig(
    String url,
    String prompt,
    String name,
    String description,
    String agentRef,
    Long timeout,
    String resultVariable
) {
    /** Suffix of the default result variable name: {@code <activityId>Result}. */
    public static final String DEFAULT_RESULT_VARIABLE_SUFFIX = "Result";

    /** Backward-compatible 4-arg constructor (agentRef, timeout and resultVariable default to null). */
    public A2aRemoteCallConfig(String url, String prompt, String name, String description) {
        this(url, prompt, name, description, null, null, null);
    }

    /** Backward-compatible 5-arg constructor (timeout and resultVariable default to null). */
    public A2aRemoteCallConfig(String url, String prompt, String name, String description, String agentRef) {
        this(url, prompt, name, description, agentRef, null, null);
    }

    /** Backward-compatible 6-arg constructor (resultVariable defaults to null). */
    public A2aRemoteCallConfig(String url, String prompt, String name, String description, String agentRef,
                               Long timeout) {
        this(url, prompt, name, description, agentRef, timeout, null);
    }

    /**
     * Returns the variable name that receives the agent's response: the configured
     * {@code resultVariable}, or {@code <activityId>Result} when none is configured.
     *
     * @param activityId the id of the service task
     */
    public String resultVariableOrDefault(String activityId) {
        return resultVariable != null && !resultVariable.isBlank()
                ? resultVariable
                : activityId + DEFAULT_RESULT_VARIABLE_SUFFIX;
    }
}
