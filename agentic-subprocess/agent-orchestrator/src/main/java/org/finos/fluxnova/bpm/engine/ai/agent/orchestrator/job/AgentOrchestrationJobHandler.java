package org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.job;

import org.finos.fluxnova.bpm.engine.RepositoryService;
import org.finos.fluxnova.bpm.engine.RuntimeService;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentContextSpec;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolCatalogue;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.ResolvedContext;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.registry.AgentContextSpecRegistry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.registry.AgentToolCatalogueRegistry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.runtime.AgentContextResolver;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.runtime.AgentToolCatalogueEnricher;
import org.finos.fluxnova.bpm.engine.ai.agent.llm.service.LlmService;
import org.finos.fluxnova.bpm.engine.ai.agent.model.AgentConfig;
import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.model.AgentOrchestrationConfig;
import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.model.ToolResult;
import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.service.AgentTerminationHandler;
import org.finos.fluxnova.bpm.engine.ai.agent.service.ToolInvocationService;
import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.state.AgentStateManager;
import org.finos.fluxnova.bpm.engine.ai.agent.registry.AgentConfigRegistry;
import org.finos.fluxnova.bpm.engine.impl.interceptor.CommandContext;
import org.finos.fluxnova.bpm.engine.impl.jobexecutor.JobHandler;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.JobEntity;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.MessageEntity;
import org.finos.fluxnova.bpm.engine.shared.model.ConversationEntry;
import org.finos.fluxnova.bpm.engine.shared.model.LlmResponse;
import org.finos.fluxnova.bpm.engine.shared.model.ToolCallRequest;
import org.finos.fluxnova.bpm.engine.shared.model.ToolInvocationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Job handler that drives a single step of the scope execution loop.
 *
 * <p>Each execution of this handler represents one turn: it reads the current
 * conversation history and any buffered tool results from scope-local variables,
 * resolves the agent configuration and tool catalogue, calls the LLM, and then
 * either dispatches the tool activities the LLM requested or signals completion
 * of the scope if the LLM returned no tool calls.
 *
 * <p>Two entry paths are handled by a single handler type:
 * <ul>
 *   <li><b>Entry</b> — a fresh turn triggered on scope entry
 *       ({@link AgentOrchestrationConfig#forEntry()}).</li>
 *   <li><b>Tool completion</b> — a continuation triggered when a dispatched tool
 *       activity finishes ({@link AgentOrchestrationConfig#forToolCompletion(ToolResult)}).
 *       The handler accumulates results until all pending tools are complete, then
 *       proceeds to the next LLM call.</li>
 * </ul>
 */
public class AgentOrchestrationJobHandler implements JobHandler<AgentOrchestrationConfig> {

    private static final Logger LOG = LoggerFactory.getLogger(AgentOrchestrationJobHandler.class);

    public static final String TYPE = "agent-orchestration-step";

    /**
     * Seed user turn for the first LLM call. Without it, the entry-turn conversation is
     * system-only (system prompt + context), which many models — local ones especially —
     * won't act on: they narrate instead of emitting tool calls. A user turn kicks off the loop.
     * TODO: make this configurable via an agent:config attribute (e.g. task/userPrompt).
     */
    private static final String INITIAL_USER_PROMPT =
            "Begin. Use the available tools to complete the task, then respond and stop.";

    private final AgentConfigRegistry agentConfigRegistry;
    private final AgentToolCatalogueRegistry toolCatalogueRegistry;
    private final AgentContextSpecRegistry contextSpecRegistry;
    private final AgentContextResolver contextResolver;
    private final LlmService llmService;
    private final ToolInvocationService toolInvocationService;
    private final AgentStateManager stateManager;
    private final AgentTerminationHandler agentTerminationHandler;
    /** Applied in order to the resolved catalogue on every turn; may be empty. */
    private final List<AgentToolCatalogueEnricher> catalogueEnrichers;

    public AgentOrchestrationJobHandler(AgentConfigRegistry agentConfigRegistry,
            AgentToolCatalogueRegistry toolCatalogueRegistry,
            AgentContextSpecRegistry contextSpecRegistry, AgentContextResolver contextResolver,
            LlmService llmService,
            ToolInvocationService toolInvocationService, AgentStateManager stateManager,
            AgentTerminationHandler agentTerminationHandler) {
        this(agentConfigRegistry, toolCatalogueRegistry, contextSpecRegistry, contextResolver,
                llmService, toolInvocationService, stateManager, agentTerminationHandler,
                List.of());
    }

    /**
     * @param catalogueEnrichers applied in order to the resolved tool catalogue on every turn,
     *                           against the agentic scope execution; may be empty
     */
    public AgentOrchestrationJobHandler(AgentConfigRegistry agentConfigRegistry,
            AgentToolCatalogueRegistry toolCatalogueRegistry,
            AgentContextSpecRegistry contextSpecRegistry, AgentContextResolver contextResolver,
            LlmService llmService,
            ToolInvocationService toolInvocationService, AgentStateManager stateManager,
            AgentTerminationHandler agentTerminationHandler,
            List<AgentToolCatalogueEnricher> catalogueEnrichers) {
        this.catalogueEnrichers = List.copyOf(catalogueEnrichers);
        this.agentConfigRegistry = agentConfigRegistry;
        this.toolCatalogueRegistry = toolCatalogueRegistry;
        this.contextSpecRegistry = contextSpecRegistry;
        this.contextResolver = contextResolver;
        this.llmService = llmService;
        this.toolInvocationService = toolInvocationService;
        this.stateManager = stateManager;
        this.agentTerminationHandler = agentTerminationHandler;
    }

    @Override
    public String getType() {
        return TYPE;
    }

    @Override
    public void execute(AgentOrchestrationConfig orchestratorConfig, ExecutionEntity execution,
            CommandContext commandContext, String tenantId) {
        String scopeExecutionId = execution.getId();
        LOG.debug("execute() called for scope '{}', hasToolResult={}, isActive={}, " +
                        "revision='{}', thread={}",
                scopeExecutionId,
                orchestratorConfig.hasToolResult(),
                execution.isActive(),
                execution.getRevision(),
                Thread.currentThread().getName());

        LOG.debug("execution hierarchy: id='{}', parentId='{}', superExecutionId='{}', " +
                        "isScope={}, isActive={}, activityId='{}'",
                execution.getId(),
                execution.getParentId(),
                execution.getSuperExecutionId(),
                execution.isScope(),
                execution.isActive(),
                execution.getActivityId());

        RuntimeService runtimeService = execution.getProcessEngineServices().getRuntimeService();
        RepositoryService repositoryService = execution.getProcessEngineServices().getRepositoryService();

        if (!execution.isActive()) {
            LOG.debug("Scope execution '{}' is no longer active, skipping orchestration step",
                    scopeExecutionId);
            return;
        }

        if (orchestratorConfig.hasToolResult()) {
            ToolResult result = orchestratorConfig.toolResult();

            if (!stateManager.isPendingToolCall(runtimeService, scopeExecutionId, result.toolCallId())) {
                LOG.debug(
                        "ToolResult '{}' not in pending set, discarding (duplicate or late arrival)",
                        result.toolCallId());
                return;
            }

            boolean allCompleted =
                    stateManager.completeToolCall(runtimeService, scopeExecutionId, result.toolCallId());
            LOG.debug("completeToolCall() for '{}' returned allCompleted={}", result.toolCallId(), allCompleted);

            stateManager.appendToResultBuffer(runtimeService, scopeExecutionId, result);

            if (!allCompleted) {
                LOG.debug("Not all tools completed for scope '{}', parking", scopeExecutionId);
                return;
            }
            LOG.debug("All tools completed for scope '{}', proceeding to LLM", scopeExecutionId);
            // All pending tools done — fall through to next LLM call
        }

        List<ToolResult> buffer = stateManager.loadToolResultBuffer(runtimeService, scopeExecutionId);
        List<ConversationEntry> history = stateManager.loadHistory(runtimeService, scopeExecutionId);
        history = appendToolResults(history, buffer);
        stateManager.clearToolResultBuffer(runtimeService, scopeExecutionId);

        // First turn: history is empty and the mapper would send only system messages.
        // Seed a user turn so the model actually engages the tools.
        if (history.isEmpty()) {
            history.add(ConversationEntry.user(INITIAL_USER_PROMPT));
        }

        AgentConfig agentConfig = agentConfigRegistry
                .resolve(repositoryService, execution.getProcessDefinitionId(), execution.getActivityId())
                .orElseThrow(() -> new IllegalStateException("No AgentConfig found for "
                        + execution.getProcessDefinitionId() + "/" + execution.getActivityId()));
        AgentToolCatalogue catalogue = toolCatalogueRegistry
                .resolve(repositoryService, execution.getProcessDefinitionId(), execution.getActivityId())
                .orElseThrow(() -> new IllegalStateException("No AgentToolCatalogue found for "
                        + execution.getProcessDefinitionId() + "/" + execution.getActivityId()));

        if (catalogue.tools().isEmpty()) {
            LOG.warn(
                    "Tool catalogue is empty for activity '{}' in process '{}', terminating execution '{}'",
                    execution.getActivityId(), execution.getProcessDefinitionId(),
                    scopeExecutionId);
            agentTerminationHandler.complete(runtimeService, scopeExecutionId);
            return;
        }

        catalogue = enrichCatalogue(catalogue, execution);

        // Fallback to empty spec if no context is declared — resolver will include all process
        // variables
        AgentContextSpec contextSpec = contextSpecRegistry
                .resolve(repositoryService, execution.getProcessDefinitionId(), execution.getActivityId())
                .orElse(new AgentContextSpec(execution.getProcessDefinitionId(),
                        execution.getActivityId(), List.of()));
        ResolvedContext context = contextResolver.resolve(runtimeService, scopeExecutionId, contextSpec);


        LlmResponse response =
                llmService.call(agentConfig, catalogue, context, history);
        LOG.debug("LLM response for scope '{}': toolCalls={}", scopeExecutionId, response.toolCalls());
        stateManager.saveHistory(runtimeService, scopeExecutionId, response.updatedHistory());

        if (response.toolCalls().isEmpty()) {
            LOG.debug("No tool calls returned, triggering termination for scope '{}'", scopeExecutionId);
            // Complete the process if tool call is empty
            agentTerminationHandler.complete(runtimeService, scopeExecutionId);
            return;
        }
        LOG.debug("Dispatching scope '{}': toolCalls='{}'", scopeExecutionId, response.toolCalls());
        dispatch(runtimeService, scopeExecutionId, catalogue, response.toolCalls(), execution, commandContext);
    }

    /**
     * Applies the registered {@link AgentToolCatalogueEnricher}s in order. A failing enricher
     * is logged and skipped, so a plugin problem degrades a tool description rather than
     * failing the turn (which would roll back and repeat the LLM call).
     */
    private AgentToolCatalogue enrichCatalogue(AgentToolCatalogue catalogue, ExecutionEntity execution) {
        AgentToolCatalogue current = catalogue;
        for (AgentToolCatalogueEnricher enricher : catalogueEnrichers) {
            try {
                AgentToolCatalogue enriched = enricher.enrich(current, execution);
                if (enriched != null) {
                    current = enriched;
                }
            } catch (RuntimeException e) {
                LOG.warn("Tool catalogue enricher {} failed for scope '{}', skipping it: {}",
                        enricher.getClass().getName(), execution.getId(), e.getMessage(), e);
            }
        }
        return current;
    }

    @Override
    public AgentOrchestrationConfig newConfiguration(String canonicalString) {
        return AgentOrchestrationConfig.fromCanonicalString(canonicalString);
    }

    @Override
    public void onDelete(AgentOrchestrationConfig configuration, JobEntity jobEntity) {
        // No cleanup needed
    }

    private void dispatch(RuntimeService runtimeService, String scopeExecutionId, AgentToolCatalogue catalogue,
            List<ToolCallRequest> toolCalls, ExecutionEntity execution,
            CommandContext commandContext) {
        Set<String> pending = new HashSet<>();
        for (ToolCallRequest tc : toolCalls) {
            pending.add(tc.toolCallId());
            LOG.debug("dispatch() scope='{}' registering toolCallId='{}'", scopeExecutionId, tc.toolCallId());
            ToolInvocationResult result =
                    toolInvocationService.invoke(runtimeService, scopeExecutionId, catalogue, tc);
            if (!result.success()) {
                // Synchronous failure — no BPMN activity will complete, so no listener will fire.
                // Instantiate an equivalent completion job so the failure travels through the same
                // tool-completion path as listener-driven results, keeping the pending set
                // consistent.
                ToolResult failure = ToolResult.error(tc.toolCallId(), result.errorMessage());
                MessageEntity job = new MessageEntity();
                job.setExecution(execution);
                job.setJobHandlerType(TYPE);
                job.setJobHandlerConfigurationRaw(
                        AgentOrchestrationConfig.forToolCompletion(failure).toCanonicalString());
                commandContext.getJobManager().insertAndHintJobExecutor(job);
            }
        }
        LOG.debug("dispatch() scope='{}' saving pending set={}", scopeExecutionId, pending);
        stateManager.savePendingToolCalls(runtimeService, scopeExecutionId, pending);
    }

    private List<ConversationEntry> appendToolResults(List<ConversationEntry> history,
            List<ToolResult> results) {
        List<ConversationEntry> updated = new ArrayList<>(history);
        for (ToolResult result : results) {
            Map<String, Object> resultContent =
                    result.isError() ? Map.of("error", result.errorMessage())
                            : Map.of("status", "ok");
            updated.add(ConversationEntry.tool(result.toolCallId(), resultContent));
        }
        return updated;
    }
}
