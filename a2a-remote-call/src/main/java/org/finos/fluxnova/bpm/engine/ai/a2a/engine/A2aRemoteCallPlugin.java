package org.finos.fluxnova.bpm.engine.ai.a2a.engine;

import org.finos.fluxnova.bpm.engine.ProcessEngine;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardPrefetcher;
import org.finos.fluxnova.bpm.engine.impl.bpmn.parser.BpmnParseListener;
import org.finos.fluxnova.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.finos.fluxnova.bpm.engine.impl.cfg.ProcessEnginePlugin;
import org.finos.fluxnova.bpm.engine.impl.jobexecutor.JobHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Registers A2A remote call components with the process engine.
 * <p>
 * This plugin:
 * <ul>
 *   <li>Registers the {@code a2a-remote} service task type with the engine
 *       ({@code ProcessEngineConfigurationImpl#getCustomServiceTaskTypes()}), so the BPMN parser
 *       accepts {@code fluxnova:type="a2a-remote"} instead of rejecting it as an invalid type.
 *       Types registered by other plugins are preserved.</li>
 *   <li>Registers the {@link A2aRemoteCallParseListener} as a custom post-BPMN parse listener,
 *       which assigns the {@link A2aRemoteCallActivityBehaviour} to {@code a2a-remote} tasks.</li>
 *   <li>Registers the {@link A2aCallCompletionJobHandler} that completes a waiting
 *       {@code a2a-remote} activity once its remote call has returned.</li>
 * </ul>
 * <p>
 * Registered via SPI: {@code META-INF/services/org.finos.fluxnova.bpm.engine.impl.cfg.ProcessEnginePlugin}
 * <p>
 * In Spring Boot environments, this plugin is typically created by
 * {@code A2aRemoteCallAutoConfiguration} which provides the required dependencies.
 * In standalone (non-Spring) SPI mode, the no-arg constructor is used: the task type and
 * config are registered, but no behaviour is assigned.
 */
public class A2aRemoteCallPlugin implements ProcessEnginePlugin {

    private static final Logger LOG = LoggerFactory.getLogger(A2aRemoteCallPlugin.class);

    private final A2aRemoteCallExecutor callExecutor;
    private final AgentCardPrefetcher cardPrefetcher;

    /**
     * No-arg constructor for SPI-based discovery (standalone mode without Spring).
     * No call executor is available, so no activity behaviour is set during parsing.
     */
    public A2aRemoteCallPlugin() {
        this(null, AgentCardPrefetcher.NONE);
    }

    /**
     * @param callExecutor   runs the remote calls (may be {@code null} in SPI-only mode)
     * @param cardPrefetcher fetches agent cards of agent tools in the background
     */
    public A2aRemoteCallPlugin(A2aRemoteCallExecutor callExecutor, AgentCardPrefetcher cardPrefetcher) {
        this.callExecutor = callExecutor;
        this.cardPrefetcher = cardPrefetcher;
    }

    @Override
    public void preInit(ProcessEngineConfigurationImpl processEngineConfiguration) {
        LOG.debug("A2A - Remote Call Plugin - Registering service task type, BPMN parse listener and job handler");

        Set<String> customTypes = processEngineConfiguration.getCustomServiceTaskTypes();
        if (customTypes == null) {
            customTypes = new HashSet<>();
            processEngineConfiguration.setCustomServiceTaskTypes(customTypes);
        }
        customTypes.add(A2aRemoteCallParseListener.A2A_REMOTE_TYPE);

        A2aRemoteCallParseListener parseListener =
                new A2aRemoteCallParseListener(callExecutor, cardPrefetcher);

        List<BpmnParseListener> listeners = processEngineConfiguration.getCustomPostBPMNParseListeners();
        if (listeners == null) {
            listeners = new ArrayList<>();
            processEngineConfiguration.setCustomPostBPMNParseListeners(listeners);
        }
        listeners.add(parseListener);

        List<JobHandler> jobHandlers = processEngineConfiguration.getCustomJobHandlers();
        if (jobHandlers == null) {
            jobHandlers = new ArrayList<>();
            processEngineConfiguration.setCustomJobHandlers(jobHandlers);
        }
        jobHandlers.add(new A2aCallCompletionJobHandler());

        LOG.info("A2A - Remote Call Plugin initialized - BPMN parse listener and completion job handler registered");
    }

    @Override
    public void postInit(ProcessEngineConfigurationImpl processEngineConfiguration) {
        // No post-init actions required
    }

    @Override
    public void postProcessEngineBuild(ProcessEngine processEngine) {
        // No post-build actions required
    }
}
