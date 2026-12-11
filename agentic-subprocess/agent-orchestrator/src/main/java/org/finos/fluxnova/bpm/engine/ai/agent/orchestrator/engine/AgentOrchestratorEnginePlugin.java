package org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.engine;

import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.job.AgentOrchestrationJobHandler;
import org.finos.fluxnova.bpm.engine.impl.bpmn.parser.BpmnParseListener;
import org.finos.fluxnova.bpm.engine.impl.cfg.AbstractProcessEnginePlugin;
import org.finos.fluxnova.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.finos.fluxnova.bpm.engine.impl.jobexecutor.JobHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class AgentOrchestratorEnginePlugin extends AbstractProcessEnginePlugin {

    private static final Logger log = LoggerFactory.getLogger(AgentOrchestratorEnginePlugin.class);
    private final BpmnParseListener parseListener;
    private final AgentOrchestrationJobHandler jobHandler;

    public AgentOrchestratorEnginePlugin(BpmnParseListener parseListener, AgentOrchestrationJobHandler jobHandler) {
        this.parseListener = parseListener;
        this.jobHandler = Objects.requireNonNull(jobHandler, "jobHandler");
    }

    @Override
    public void preInit(ProcessEngineConfigurationImpl processEngineConfiguration) {
        List<BpmnParseListener> existing =
                processEngineConfiguration.getCustomPostBPMNParseListeners();
        List<BpmnParseListener> listeners =
                new ArrayList<>(existing != null ? existing : List.of());
        listeners.add(parseListener);
        processEngineConfiguration.setCustomPostBPMNParseListeners(listeners);
        log.info("Registered Agent Orchestrator BPMN parse listener: {}", parseListener.getClass().getSimpleName());

        registerJobHandler(processEngineConfiguration);
    }

    /**
     * Registers the orchestration job handler with the engine. The Spring Boot starter only registers
     * {@code JobHandler} beans when {@code fluxnova.bpm.job-execution.enabled} is true, so without this the handler
     * is missing whenever job execution is disabled. Skipped if a handler of the same type is already registered
     * (e.g. by the starter).
     */
    private void registerJobHandler(ProcessEngineConfigurationImpl processEngineConfiguration) {
        List<JobHandler> existing = processEngineConfiguration.getCustomJobHandlers();
        String type = jobHandler.getType();
        if (existing != null && existing.stream().anyMatch(handler -> Objects.equals(handler.getType(), type))) {
            log.debug("Agent orchestration job handler '{}' already registered", type);
            return;
        }
        List<JobHandler> handlers = new ArrayList<>(existing != null ? existing : List.of());
        handlers.add(jobHandler);
        processEngineConfiguration.setCustomJobHandlers(handlers);
        log.info("Registered Agent Orchestrator job handler: {}", type);
    }
}