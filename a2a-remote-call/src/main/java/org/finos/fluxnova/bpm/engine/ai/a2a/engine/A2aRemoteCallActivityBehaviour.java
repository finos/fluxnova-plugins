package org.finos.fluxnova.bpm.engine.ai.a2a.engine;

import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aRemoteCallConfig;
import org.finos.fluxnova.bpm.engine.delegate.BpmnError;
import org.finos.fluxnova.bpm.engine.impl.bpmn.behavior.AbstractBpmnActivityBehavior;
import org.finos.fluxnova.bpm.engine.impl.bpmn.helper.BpmnExceptionHandler;
import org.finos.fluxnova.bpm.engine.impl.context.Context;
import org.finos.fluxnova.bpm.engine.impl.el.ExpressionManager;
import org.finos.fluxnova.bpm.engine.impl.pvm.delegate.ActivityExecution;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;
import org.finos.fluxnova.bpm.engine.shared.agent.AgentToolVariables;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Behaviour of an {@code a2a-remote} service task: calls a remote A2A agent without blocking
 * an engine transaction.
 *
 * <p>On {@link #execute}, the {@code url}, {@code prompt} and {@code agent-ref} expressions are
 * resolved and the call is scheduled with the {@link A2aRemoteCallExecutor}, which sends it
 * only after the current transaction commits. The activity then waits. When the call
 * returns, the activity is signalled with an {@link A2aCallOutcome}:
 * <ul>
 *   <li>on success, the response text is stored in the result variable
 *       ({@code resultVariable}, default {@code <activityId>Result}) and the activity
 *       leaves, so output mappings, listeners and history apply as for any task;</li>
 *   <li>on failure, a {@link BpmnError} ({@code a2a-remote-call-error} or
 *       {@code a2a-auth-error}) is propagated, catchable by an error boundary event.</li>
 * </ul>
 *
 * <p>When the activity was started as a tool by an agentic ad-hoc subprocess (it carries
 * {@link AgentToolVariables#TOOL_CALL_ID}), the prompt comes from the LLM's tool arguments
 * ({@code {"prompt": "..."}}) if present, and failures are reported to the LLM through
 * {@link AgentToolVariables#TOOL_ERROR} instead of a BPMN error, so the agent can react to
 * them.
 */
public class A2aRemoteCallActivityBehaviour extends AbstractBpmnActivityBehavior {

    private static final Logger LOG = LoggerFactory.getLogger(A2aRemoteCallActivityBehaviour.class);
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    /** Signal name used by {@link A2aCallCompletionJobHandler} to complete the activity. */
    public static final String CALL_COMPLETED_SIGNAL = "a2aCallCompleted";

    private final A2aRemoteCallExecutor callExecutor;

    public A2aRemoteCallActivityBehaviour(A2aRemoteCallExecutor callExecutor) {
        this.callExecutor = callExecutor;
    }

    @Override
    public void execute(ActivityExecution execution) throws Exception {
        ActivityImpl activity = (ActivityImpl) execution.getActivity();
        A2aRemoteCallConfig config = configOf(activity);
        boolean agentToolCall = isAgentToolCall(execution);

        A2aCallRequest request;
        try {
            String url = resolve(config.url(), execution);
            String agentRef = config.agentRef() == null ? null : resolve(config.agentRef(), execution);
            String prompt = resolvePrompt(config, execution, agentToolCall);
            if (url == null || url.isBlank()) {
                fail(execution, agentToolCall, A2aRemoteCallExecutor.ERROR_CODE,
                        "a2a-remote task '" + activity.getId() + "': url resolved to an empty value");
                return;
            }
            if (prompt == null || prompt.isBlank()) {
                fail(execution, agentToolCall, A2aRemoteCallExecutor.ERROR_CODE,
                        "a2a-remote task '" + activity.getId() + "' has no prompt: set the 'prompt' attribute"
                                + (agentToolCall ? " or call the tool with a 'prompt' argument" : ""));
                return;
            }
            request = new A2aCallRequest(execution.getId(), execution.getActivityInstanceId(),
                    activity.getId(), url, prompt, agentRef);
        } catch (RuntimeException e) {
            if (!agentToolCall) {
                // Standalone: an unresolvable expression is a modelling/data error -> incident.
                throw e;
            }
            // Agent tool: report to the LLM instead of failing the orchestration turn, which
            // would roll back and repeat the LLM call.
            reportToolError(execution, "Cannot call remote agent '" + activity.getId() + "': " + e.getMessage());
            leave(execution);
            return;
        }

        callExecutor.callAfterCommit(request);
        // Wait state: the activity is completed by signal() once the call has returned.
    }

    @Override
    public void signal(ActivityExecution execution, String signalName, Object signalData) throws Exception {
        if (!CALL_COMPLETED_SIGNAL.equals(signalName) || !(signalData instanceof A2aCallOutcome outcome)) {
            super.signal(execution, signalName, signalData);
            return;
        }
        ActivityImpl activity = (ActivityImpl) execution.getActivity();
        A2aRemoteCallConfig config = configOf(activity);

        if (outcome.success()) {
            String resultVariable = config.resultVariableOrDefault(activity.getId());
            execution.setVariable(resultVariable, outcome.responseText());
            LOG.debug("A2A - Stored response of activity '{}' in variable '{}'", activity.getId(), resultVariable);
            leave(execution);
            return;
        }
        fail(execution, isAgentToolCall(execution), outcome.errorCode(), outcome.errorMessage());
    }

    private void fail(ActivityExecution execution, boolean agentToolCall, String errorCode, String message)
            throws Exception {
        if (agentToolCall) {
            reportToolError(execution, message);
            leave(execution);
            return;
        }
        LOG.debug("A2A - Raising BPMN error '{}' on activity '{}': {}",
                errorCode, execution.getCurrentActivityId(), message);
        BpmnExceptionHandler.propagateBpmnError(new BpmnError(errorCode, message), execution);
    }

    private static void reportToolError(ActivityExecution execution, String message) {
        LOG.debug("A2A - Reporting tool error for activity '{}': {}", execution.getCurrentActivityId(), message);
        execution.setVariableLocal(AgentToolVariables.TOOL_ERROR, message);
    }

    private static boolean isAgentToolCall(ActivityExecution execution) {
        return execution.getVariable(AgentToolVariables.TOOL_CALL_ID) != null;
    }

    private static A2aRemoteCallConfig configOf(ActivityImpl activity) {
        A2aRemoteCallConfig config =
                (A2aRemoteCallConfig) activity.getProperty(A2aRemoteCallParseListener.CONFIG_PROPERTY_KEY);
        if (config == null) {
            // The parse listener assigns this behaviour only together with the config.
            throw new IllegalStateException("No A2A remote call configuration found on activity '"
                    + activity.getId() + "' although the parse listener assigned this behaviour");
        }
        return config;
    }

    /**
     * The LLM's {@code prompt} tool argument wins when the activity was started as an agent
     * tool; otherwise the configured {@code prompt} expression is used.
     */
    private static String resolvePrompt(A2aRemoteCallConfig config, ActivityExecution execution,
                                        boolean agentToolCall) {
        if (agentToolCall) {
            String fromArguments = promptFromArguments(execution.getVariable(AgentToolVariables.TOOL_ARGUMENTS));
            if (fromArguments != null && !fromArguments.isBlank()) {
                return fromArguments;
            }
        }
        return config.prompt() == null ? null : resolve(config.prompt(), execution);
    }

    static String promptFromArguments(Object arguments) {
        if (!(arguments instanceof String json) || json.isBlank()) {
            return null;
        }
        try {
            JsonNode prompt = MAPPER.readTree(json).get("prompt");
            return prompt != null && prompt.isString() ? prompt.asString() : null;
        } catch (RuntimeException e) {
            LOG.debug("A2A - Tool arguments are not valid JSON, ignoring them: {}", e.getMessage());
            return null;
        }
    }

    private static String resolve(String value, ActivityExecution execution) {
        if (!value.contains("${") && !value.contains("#{")) {
            return value;
        }
        ExpressionManager expressionManager = Context.getProcessEngineConfiguration().getExpressionManager();
        Object resolved = expressionManager.createExpression(value).getValue(execution);
        return resolved == null ? null : resolved.toString();
    }
}
