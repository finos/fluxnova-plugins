package org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.engine;

import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.job.AgentOrchestrationJobHandler;
import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.model.AgentOrchestrationConfig;
import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.model.ToolResult;
import org.finos.fluxnova.bpm.engine.delegate.DelegateExecution;
import org.finos.fluxnova.bpm.engine.delegate.ExecutionListener;
import org.finos.fluxnova.bpm.engine.impl.context.Context;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.MessageEntity;
import org.finos.fluxnova.bpm.engine.shared.agent.AgentToolVariables;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * End listener on every tool activity of an agentic scope. Turns the end of a tool
 * activity that the orchestrator started into a tool-completion job for the next turn.
 *
 * <p>The tool call is correlated through {@link AgentToolVariables#TOOL_CALL_ID}. If the
 * activity set {@link AgentToolVariables#TOOL_ERROR}, the tool call is reported to the LLM
 * as failed with that message; otherwise it is reported as successful.
 */
public class SubprocessToolCompletionListener implements ExecutionListener {

    private static final Logger LOG =
            LoggerFactory.getLogger(SubprocessToolCompletionListener.class);

    @Override
    public void notify(DelegateExecution execution) {
        String toolCallId = (String) execution.getVariable(AgentToolVariables.TOOL_CALL_ID);
        if (toolCallId == null) {
            LOG.warn("Skipping tool result processing for execution '{}' - no toolCallId found",
                    execution.getId());
            return;
        }

        ExecutionEntity execEntity = (ExecutionEntity) execution;
        ExecutionEntity scope = execEntity.getParent();
        while (scope != null && !scope.isScope()) {
            scope = scope.getParent();
        }

        Object toolError = execution.getVariable(AgentToolVariables.TOOL_ERROR);
        ToolResult result = toolError != null
                ? ToolResult.error(toolCallId, String.valueOf(toolError))
                : new ToolResult(toolCallId, execution.getCurrentActivityId(), null);
        if (result.isError()) {
            LOG.debug("Tool activity '{}' reported an error for toolCallId '{}': {}",
                    execution.getCurrentActivityId(), toolCallId, toolError);
        }

        MessageEntity job = new MessageEntity();
        job.setExecution(scope);
        job.setJobHandlerType(AgentOrchestrationJobHandler.TYPE);
        job.setJobHandlerConfigurationRaw(
                AgentOrchestrationConfig.forToolCompletion(result).toCanonicalString());

        Context.getCommandContext().getJobManager().insertAndHintJobExecutor(job);
    }
}
