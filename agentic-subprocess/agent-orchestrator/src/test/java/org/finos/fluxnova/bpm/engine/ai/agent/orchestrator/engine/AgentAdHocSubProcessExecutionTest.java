package org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.engine;

import org.finos.fluxnova.bpm.engine.BpmnParseException;
import org.finos.fluxnova.bpm.engine.ManagementService;
import org.finos.fluxnova.bpm.engine.ProcessEngine;
import org.finos.fluxnova.bpm.engine.ProcessEngineException;
import org.finos.fluxnova.bpm.engine.RepositoryService;
import org.finos.fluxnova.bpm.engine.RuntimeService;
import org.finos.fluxnova.bpm.engine.ai.agent.autoconfigure.AgentConfigEnginePlugin;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.AdHocSubProcessCatalogueBuilder;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract.BpmnExtensionContextSpecBuilder;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.registry.AgentContextSpecRegistry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.registry.AgentToolCatalogueRegistry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.runtime.AgentContextResolver;
import org.finos.fluxnova.bpm.engine.ai.agent.extract.AgentConfigExtractor;
import org.finos.fluxnova.bpm.engine.ai.agent.llm.service.LlmService;
import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.job.AgentOrchestrationJobHandler;
import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.service.AdHocSubprocessTerminator;
import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.state.AgentStateManager;
import org.finos.fluxnova.bpm.engine.ai.agent.registry.AgentConfigRegistry;
import org.finos.fluxnova.bpm.engine.ai.agent.service.AdHocActivityToolInvocationServiceImpl;
import org.finos.fluxnova.bpm.engine.delegate.BpmnError;
import org.finos.fluxnova.bpm.engine.delegate.DelegateExecution;
import org.finos.fluxnova.bpm.engine.delegate.JavaDelegate;
import org.finos.fluxnova.bpm.engine.impl.bpmn.parser.BpmnParseListener;
import org.finos.fluxnova.bpm.engine.impl.cfg.AbstractProcessEnginePlugin;
import org.finos.fluxnova.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.finos.fluxnova.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.finos.fluxnova.bpm.engine.impl.jobexecutor.JobHandler;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.JobEntity;
import org.finos.fluxnova.bpm.engine.runtime.Job;
import org.finos.fluxnova.bpm.engine.runtime.ProcessInstance;
import org.finos.fluxnova.bpm.engine.shared.model.ConversationEntry;
import org.finos.fluxnova.bpm.engine.shared.model.LlmResponse;
import org.finos.fluxnova.bpm.engine.shared.model.ToolCallRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * In-memory engine tests for {@link AgentAdHocSubProcessActivityBehavior} and
 * {@link AdHocAgentOrchestrationParseListener}.
 */
class AgentAdHocSubProcessExecutionTest {

    private static final String PROCESS_KEY = "agentFragmentProcess";
    private static final String AD_HOC_ID = "agentScope";
    private static final String RECORDING_DELEGATE = RecordingDelegate.class.getName();
    private static final String FAILING_DELEGATE = FailingDelegate.class.getName();

    private static ProcessEngine processEngine;
    private static RepositoryService repositoryService;
    private static RuntimeService runtimeService;
    private static ManagementService managementService;
    private static LlmService llmService;

    private String deploymentId;

    @BeforeAll
    static void startEngine() {
        llmService = mock(LlmService.class);

        AgentConfigRegistry configRegistry = new AgentConfigRegistry(new AgentConfigExtractor());
        AgentToolCatalogueRegistry catalogueRegistry =
                new AgentToolCatalogueRegistry(configRegistry, new AdHocSubProcessCatalogueBuilder());
        AgentContextSpecRegistry contextSpecRegistry =
                new AgentContextSpecRegistry(configRegistry, new BpmnExtensionContextSpecBuilder());
        AgentContextResolver contextResolver = new AgentContextResolver();
        AgentStateManager stateManager = new AgentStateManager();
        AdHocSubprocessTerminator terminator = new AdHocSubprocessTerminator();
        AdHocActivityToolInvocationServiceImpl toolInvocationService =
                new AdHocActivityToolInvocationServiceImpl();

        AgentOrchestrationJobHandler jobHandler = new AgentOrchestrationJobHandler(
                configRegistry,
                catalogueRegistry,
                contextSpecRegistry,
                contextResolver,
                llmService,
                toolInvocationService,
                stateManager,
                terminator);

        AdHocAgentOrchestrationParseListener parseListener =
                new AdHocAgentOrchestrationParseListener(
                        new AgentSubprocessEntryListener(),
                        new SubprocessToolCompletionListener());

        StandaloneInMemProcessEngineConfiguration config =
                new StandaloneInMemProcessEngineConfiguration();
        config.setProcessEngineName("agent-fragment-test-engine");
        config.setJdbcUrl("jdbc:h2:mem:agent-fragment-test;DB_CLOSE_DELAY=-1");
        config.setJobExecutorActivate(false);
        config.setEnforceHistoryTimeToLive(false);
        config.setProcessEnginePlugins(List.of(
                new AgentConfigEnginePlugin(),
                new AbstractProcessEnginePlugin() {
                    @Override
                    public void preInit(ProcessEngineConfigurationImpl engineConfig) {
                        List<BpmnParseListener> existingListeners =
                                engineConfig.getCustomPostBPMNParseListeners();
                        List<BpmnParseListener> listeners = new ArrayList<>(
                                existingListeners != null ? existingListeners : List.of());
                        listeners.add(parseListener);
                        engineConfig.setCustomPostBPMNParseListeners(listeners);

                        List<JobHandler> handlers = engineConfig.getCustomJobHandlers();
                        if (handlers == null) {
                            handlers = new ArrayList<>();
                            engineConfig.setCustomJobHandlers(handlers);
                        }
                        boolean alreadyRegistered = handlers.stream()
                                .anyMatch(h -> AgentOrchestrationJobHandler.TYPE.equals(h.getType()));
                        if (!alreadyRegistered) {
                            handlers.add(jobHandler);
                        }
                    }
                }));

        processEngine = config.buildProcessEngine();
        repositoryService = processEngine.getRepositoryService();
        runtimeService = processEngine.getRuntimeService();
        managementService = processEngine.getManagementService();
    }

    @AfterAll
    static void stopEngine() {
        if (processEngine != null) {
            processEngine.close();
        }
    }

    @AfterEach
    void cleanup() {
        reset(llmService);
        if (deploymentId != null) {
            repositoryService.deleteDeployment(deploymentId, true);
            deploymentId = null;
        }
    }

    // -----------------------------------------------------------------------
    // autoComplete handling
    // -----------------------------------------------------------------------

    @Test
    void autoCompleteOmitted_withoutCompletionCondition_staysOpenAcrossToolTurn() {
        deploy(agentXml("", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%s"/>
                """.formatted(RECORDING_DELEGATE)));

        when(llmService.call(any(), any(), any(), anyList()))
                .thenReturn(toolCallResponse("call-1", "toolA"))
                .thenReturn(doneResponse());

        ProcessInstance pi = runtimeService.startProcessInstanceByKey(PROCESS_KEY);

        // Turn 1: dispatches toolA synchronously; subprocess must stay open waiting for completion job
        executeNextJob(pi);
        assertProcessRunning(pi);

        // Turn 2: processes tool completion job and finishes
        executeNextJob(pi);
        verify(llmService, times(2)).call(any(), any(), any(), anyList());
        assertProcessEnded(pi);
    }

    @Test
    void autoCompleteOmitted_withCompletionConditionFalse_deploysAndCompletes() {
        deploy(agentXml("", "<completionCondition>${false}</completionCondition>", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%s"/>
                """.formatted(RECORDING_DELEGATE)));

        when(llmService.call(any(), any(), any(), anyList()))
                .thenReturn(toolCallResponse("call-1", "toolA"))
                .thenReturn(doneResponse());

        ProcessInstance pi = runtimeService.startProcessInstanceByKey(PROCESS_KEY);

        executeNextJob(pi);
        assertProcessRunning(pi);

        executeNextJob(pi);
        verify(llmService, times(2)).call(any(), any(), any(), anyList());
        assertProcessEnded(pi);
    }

    @Test
    void explicitCamundaAutoCompleteTrue_failsDeployment() {
        String xml = agentXml("camunda:autoComplete=\"true\"", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%s"/>
                """.formatted(RECORDING_DELEGATE));

        Exception ex = assertThrows(Exception.class, () -> deploy(xml));
        assertTrue(ex instanceof BpmnParseException || ex instanceof ProcessEngineException);
        assertTrue(ex.getMessage().contains("autoComplete"));
    }

    @Test
    void explicitFluxnovaAutoCompleteTrue_failsDeployment() {
        String xml = agentXml("fluxnova:autoComplete=\"true\"", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%s"/>
                """.formatted(RECORDING_DELEGATE));

        Exception ex = assertThrows(Exception.class, () -> deploy(xml));
        assertTrue(ex instanceof BpmnParseException || ex instanceof ProcessEngineException);
        assertTrue(ex.getMessage().contains("autoComplete"));
    }

    // -----------------------------------------------------------------------
    // Fragment execution: chains, gateways, loops, embedded subprocesses
    // -----------------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    void sequentialChainWithAsyncStep_emitsCompletionOnlyAfterFinalActivity() {
        deploy(agentXml("", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%1$s">
                  <outgoing>f1</outgoing>
                </serviceTask>
                <sequenceFlow id="f1" sourceRef="toolA" targetRef="stepB"/>
                <serviceTask id="stepB" name="Step B" camunda:asyncBefore="true" camunda:class="%1$s">
                  <incoming>f1</incoming>
                  <outgoing>f2</outgoing>
                </serviceTask>
                <sequenceFlow id="f2" sourceRef="stepB" targetRef="stepC"/>
                <serviceTask id="stepC" name="Step C" camunda:class="%1$s">
                  <incoming>f2</incoming>
                </serviceTask>
                """.formatted(RECORDING_DELEGATE)));

        when(llmService.call(any(), any(), any(), anyList()))
                .thenReturn(toolCallResponse("call-chain", "toolA"))
                .thenReturn(doneResponse());

        ProcessInstance pi = runtimeService.startProcessInstanceByKey(PROCESS_KEY);

        // Turn 1: runs toolA and pauses before stepB; no tool completion job should exist yet
        executeNextJob(pi);
        List<String> afterStarter =
                (List<String>) runtimeService.getVariable(pi.getId(), "executedActivities");
        assertEquals(List.of("toolA"), afterStarter);
        assertEquals(1, jobsFor(pi).size());
        List<Job> pendingBeforeStepB = jobsFor(pi, "stepB");
        assertEquals(1, pendingBeforeStepB.size());

        // Execute stepB (asyncBefore) -> runs stepB and stepC -> emits exactly one tool completion job
        managementService.executeJob(pendingBeforeStepB.get(0).getId());
        List<String> afterChain =
                (List<String>) runtimeService.getVariable(pi.getId(), "executedActivities");
        assertEquals(List.of("toolA", "stepB", "stepC"), afterChain);
        List<Job> completionJobs = jobsFor(pi);
        assertEquals(1, completionJobs.size());
        assertEquals(AgentOrchestrationJobHandler.TYPE,
                ((JobEntity) completionJobs.get(0)).getJobHandlerType());

        // Turn 2: processes tool completion and ends
        executeNextJob(pi);
        verify(llmService, times(2)).call(any(), any(), any(), anyList());
        assertProcessEnded(pi);
    }

    @Test
    @SuppressWarnings("unchecked")
    void exclusiveGatewayFragment_completesWhenSelectedTerminalActivityFinishes() {
        deploy(agentXml("", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%1$s">
                  <outgoing>toGw</outgoing>
                </serviceTask>
                <sequenceFlow id="toGw" sourceRef="toolA" targetRef="condGw"/>
                <exclusiveGateway id="condGw" default="toLow">
                  <incoming>toGw</incoming>
                  <outgoing>toHigh</outgoing>
                  <outgoing>toLow</outgoing>
                </exclusiveGateway>
                <sequenceFlow id="toHigh" sourceRef="condGw" targetRef="highPath">
                  <conditionExpression xsi:type="tFormalExpression">${score &gt;= 700}</conditionExpression>
                </sequenceFlow>
                <sequenceFlow id="toLow" sourceRef="condGw" targetRef="lowPath"/>
                <serviceTask id="highPath" name="High Path" camunda:class="%1$s">
                  <incoming>toHigh</incoming>
                </serviceTask>
                <serviceTask id="lowPath" name="Low Path" camunda:class="%1$s">
                  <incoming>toLow</incoming>
                </serviceTask>
                """.formatted(RECORDING_DELEGATE)));

        when(llmService.call(any(), any(), any(), anyList()))
                .thenReturn(toolCallResponse("call-cond", "toolA"))
                .thenReturn(doneResponse());

        ProcessInstance pi = runtimeService.startProcessInstanceByKey(
                PROCESS_KEY, Map.of("score", 750));

        executeNextJob(pi);
        List<String> executed =
                (List<String>) runtimeService.getVariable(pi.getId(), "executedActivities");
        assertEquals(List.of("toolA", "highPath"), executed);
        assertEquals(1, jobsFor(pi).size());

        executeNextJob(pi);
        verify(llmService, times(2)).call(any(), any(), any(), anyList());
        assertProcessEnded(pi);
    }

    @Test
    @SuppressWarnings("unchecked")
    void boundedLoopFragment_completesOnlyWhenLoopExitsAndFinalStepFinishes() {
        deploy(agentXml("", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%1$s">
                  <outgoing>toLoopStep</outgoing>
                </serviceTask>
                <sequenceFlow id="toLoopStep" sourceRef="toolA" targetRef="loopStep"/>
                <serviceTask id="loopStep" name="Loop Step" camunda:class="%1$s">
                  <incoming>toLoopStep</incoming>
                  <incoming>loopBack</incoming>
                  <outgoing>toLoopGw</outgoing>
                </serviceTask>
                <sequenceFlow id="toLoopGw" sourceRef="loopStep" targetRef="loopGw"/>
                <exclusiveGateway id="loopGw" default="loopExitFlow">
                  <incoming>toLoopGw</incoming>
                  <outgoing>loopBack</outgoing>
                  <outgoing>loopExitFlow</outgoing>
                </exclusiveGateway>
                <sequenceFlow id="loopBack" sourceRef="loopGw" targetRef="loopStep">
                  <conditionExpression xsi:type="tFormalExpression">${loopIterations &lt; 3}</conditionExpression>
                </sequenceFlow>
                <sequenceFlow id="loopExitFlow" sourceRef="loopGw" targetRef="finalStep"/>
                <serviceTask id="finalStep" name="Final Step" camunda:class="%1$s">
                  <incoming>loopExitFlow</incoming>
                </serviceTask>
                """.formatted(RECORDING_DELEGATE)));

        when(llmService.call(any(), any(), any(), anyList()))
                .thenReturn(toolCallResponse("call-loop", "toolA"))
                .thenReturn(doneResponse());

        ProcessInstance pi = runtimeService.startProcessInstanceByKey(
                PROCESS_KEY, Map.of("loopIterations", 0));

        executeNextJob(pi);
        List<String> executed =
                (List<String>) runtimeService.getVariable(pi.getId(), "executedActivities");
        assertEquals(List.of("toolA", "loopStep", "loopStep", "loopStep", "finalStep"), executed);
        assertEquals(1, jobsFor(pi).size());

        executeNextJob(pi);
        verify(llmService, times(2)).call(any(), any(), any(), anyList());
        assertProcessEnded(pi);
    }

    @Test
    @SuppressWarnings("unchecked")
    void embeddedSubProcessTool_withInternalParallelForkAndAsyncBranch_completesOnceAfterJoin() {
        deploy(agentXml("", "", """
                <subProcess id="parallelTool" name="Parallel Tool">
                  <startEvent id="subStart"><outgoing>s1</outgoing></startEvent>
                  <sequenceFlow id="s1" sourceRef="subStart" targetRef="subFork"/>
                  <parallelGateway id="subFork">
                    <incoming>s1</incoming>
                    <outgoing>s2</outgoing>
                    <outgoing>s3</outgoing>
                  </parallelGateway>
                  <sequenceFlow id="s2" sourceRef="subFork" targetRef="branchSync"/>
                  <sequenceFlow id="s3" sourceRef="subFork" targetRef="branchAsync"/>
                  <serviceTask id="branchSync" name="Sync Branch" camunda:class="%1$s">
                    <incoming>s2</incoming>
                    <outgoing>s4</outgoing>
                  </serviceTask>
                  <serviceTask id="branchAsync" name="Async Branch" camunda:asyncBefore="true" camunda:class="%1$s">
                    <incoming>s3</incoming>
                    <outgoing>s5</outgoing>
                  </serviceTask>
                  <sequenceFlow id="s4" sourceRef="branchSync" targetRef="subJoin"/>
                  <sequenceFlow id="s5" sourceRef="branchAsync" targetRef="subJoin"/>
                  <parallelGateway id="subJoin">
                    <incoming>s4</incoming>
                    <incoming>s5</incoming>
                    <outgoing>s6</outgoing>
                  </parallelGateway>
                  <sequenceFlow id="s6" sourceRef="subJoin" targetRef="subEnd"/>
                  <endEvent id="subEnd"><incoming>s6</incoming></endEvent>
                </subProcess>
                """.formatted(RECORDING_DELEGATE)));

        when(llmService.call(any(), any(), any(), anyList()))
                .thenReturn(toolCallResponse("call-sub", "parallelTool"))
                .thenReturn(doneResponse());

        ProcessInstance pi = runtimeService.startProcessInstanceByKey(PROCESS_KEY);

        // Turn 1: triggers parallelTool; sync branch runs and waits at subJoin, async branch queued
        executeNextJob(pi);
        List<String> afterSync =
                (List<String>) runtimeService.getVariable(pi.getId(), "executedActivities");
        assertEquals(List.of("branchSync"), afterSync);
        assertEquals(1, jobsFor(pi).size());
        List<Job> asyncJobs = jobsFor(pi, "branchAsync");
        assertEquals(1, asyncJobs.size());

        // Execute async branch -> joins -> embedded subprocess completes -> single completion job
        managementService.executeJob(asyncJobs.get(0).getId());
        List<String> afterJoin =
                (List<String>) runtimeService.getVariable(pi.getId(), "executedActivities");
        assertEquals(List.of("branchSync", "branchAsync"), afterJoin);
        List<Job> completionJobs = jobsFor(pi);
        assertEquals(1, completionJobs.size());
        assertEquals(AgentOrchestrationJobHandler.TYPE,
                ((JobEntity) completionJobs.get(0)).getJobHandlerType());

        // Turn 2: processes single tool completion and ends
        executeNextJob(pi);
        verify(llmService, times(2)).call(any(), any(), any(), anyList());
        assertProcessEnded(pi);
    }

    // -----------------------------------------------------------------------
    // Overlap cases (previously regressed by starter-keyed fragment tracking)
    // -----------------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    void overlappingCallsToSameTool_syncStarterToAsyncStep_bothCompleteWithoutStalling() {
        deploy(agentXml("", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%1$s">
                  <outgoing>toAsync</outgoing>
                </serviceTask>
                <sequenceFlow id="toAsync" sourceRef="toolA" targetRef="asyncStep"/>
                <serviceTask id="asyncStep" name="Async Step" camunda:asyncBefore="true" camunda:class="%1$s">
                  <incoming>toAsync</incoming>
                </serviceTask>
                """.formatted(RECORDING_DELEGATE)));

        when(llmService.call(any(), any(), any(), anyList()))
                .thenReturn(parallelToolCallResponse(
                        new ToolCallRequest("call-1", "toolA"),
                        new ToolCallRequest("call-2", "toolA")))
                .thenReturn(doneResponse());

        ProcessInstance pi = runtimeService.startProcessInstanceByKey(PROCESS_KEY);

        // Turn 1: dispatches call-1 and call-2 for toolA; both execute toolA and pause at asyncStep
        executeNextJob(pi);
        assertEquals(2, jobsFor(pi).size());
        List<Job> asyncStepJobs = jobsFor(pi, "asyncStep");
        assertEquals(2, asyncStepJobs.size());

        // Drain both asyncStep jobs; each must emit its own tool-completion job
        for (Job job : asyncStepJobs) {
            managementService.executeJob(job.getId());
        }

        List<Job> completionJobs = jobsFor(pi);
        assertEquals(2, completionJobs.size());
        assertTrue(completionJobs.stream()
                .allMatch(j -> AgentOrchestrationJobHandler.TYPE.equals(
                        ((JobEntity) j).getJobHandlerType())));

        // Execute both completion jobs; second triggers next LLM turn and ends process
        for (Job job : completionJobs) {
            managementService.executeJob(job.getId());
        }

        ArgumentCaptor<List<ConversationEntry>> historyCaptor = ArgumentCaptor.forClass(List.class);
        verify(llmService, times(2)).call(any(), any(), any(), historyCaptor.capture());

        Set<String> reportedToolCallIds = historyCaptor.getAllValues().get(1).stream()
                .filter(e -> e.toolCallId() != null)
                .map(ConversationEntry::toolCallId)
                .collect(Collectors.toSet());
        assertEquals(Set.of("call-1", "call-2"), reportedToolCallIds);
        assertProcessEnded(pi);
    }

    @Test
    @SuppressWarnings("unchecked")
    void twoToolsJoiningAtSharedAsyncStep_bothCompleteWithoutStalling() {
        deploy(agentXml("", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%1$s">
                  <outgoing>fromA</outgoing>
                </serviceTask>
                <serviceTask id="toolB" name="Tool B" camunda:class="%1$s">
                  <outgoing>fromB</outgoing>
                </serviceTask>
                <sequenceFlow id="fromA" sourceRef="toolA" targetRef="sharedAsync"/>
                <sequenceFlow id="fromB" sourceRef="toolB" targetRef="sharedAsync"/>
                <serviceTask id="sharedAsync" name="Shared Async" camunda:asyncBefore="true" camunda:class="%1$s">
                  <incoming>fromA</incoming>
                  <incoming>fromB</incoming>
                </serviceTask>
                """.formatted(RECORDING_DELEGATE)));

        when(llmService.call(any(), any(), any(), anyList()))
                .thenReturn(parallelToolCallResponse(
                        new ToolCallRequest("call-a", "toolA"),
                        new ToolCallRequest("call-b", "toolB")))
                .thenReturn(doneResponse());

        ProcessInstance pi = runtimeService.startProcessInstanceByKey(PROCESS_KEY);

        // Turn 1: dispatches toolA and toolB; both pause at sharedAsync
        executeNextJob(pi);
        assertEquals(2, jobsFor(pi).size());
        List<Job> sharedJobs = jobsFor(pi, "sharedAsync");
        assertEquals(2, sharedJobs.size());

        for (Job job : sharedJobs) {
            managementService.executeJob(job.getId());
        }

        List<Job> completionJobs = jobsFor(pi);
        assertEquals(2, completionJobs.size());
        assertTrue(completionJobs.stream()
                .allMatch(j -> AgentOrchestrationJobHandler.TYPE.equals(
                        ((JobEntity) j).getJobHandlerType())));

        for (Job job : completionJobs) {
            managementService.executeJob(job.getId());
        }

        ArgumentCaptor<List<ConversationEntry>> historyCaptor = ArgumentCaptor.forClass(List.class);
        verify(llmService, times(2)).call(any(), any(), any(), historyCaptor.capture());

        Set<String> reportedToolCallIds = historyCaptor.getAllValues().get(1).stream()
                .filter(e -> e.toolCallId() != null)
                .map(ConversationEntry::toolCallId)
                .collect(Collectors.toSet());
        assertEquals(Set.of("call-a", "call-b"), reportedToolCallIds);
        assertProcessEnded(pi);
    }

    @Test
    @SuppressWarnings("unchecked")
    void interruptingBoundaryErrorEventOnTool_deploysAndCompletesRecoveryPath() {
        deploy(agentXml("", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%1$s"/>
                <boundaryEvent id="errBoundary" attachedToRef="toolA" cancelActivity="true">
                  <outgoing>toRecovery</outgoing>
                  <errorEventDefinition/>
                </boundaryEvent>
                <sequenceFlow id="toRecovery" sourceRef="errBoundary" targetRef="recoveryTask"/>
                <serviceTask id="recoveryTask" name="Recovery Task" camunda:class="%2$s">
                  <incoming>toRecovery</incoming>
                </serviceTask>
                """.formatted(FAILING_DELEGATE, RECORDING_DELEGATE)));

        when(llmService.call(any(), any(), any(), anyList()))
                .thenReturn(toolCallResponse("call-err", "toolA"))
                .thenReturn(doneResponse());

        ProcessInstance pi = runtimeService.startProcessInstanceByKey(PROCESS_KEY);

        executeNextJob(pi);
        List<String> executed =
                (List<String>) runtimeService.getVariable(pi.getId(), "executedActivities");
        assertEquals(List.of("recoveryTask"), executed);
        assertEquals(1, jobsFor(pi).size());

        executeNextJob(pi);
        verify(llmService, times(2)).call(any(), any(), any(), anyList());
        assertProcessEnded(pi);
    }

    // -----------------------------------------------------------------------
    // Parse-time fork validation (real BpmnParse XML)
    // -----------------------------------------------------------------------

    @Test
    void deployWithParallelGatewayInToolPath_failsWithEmbeddedSubprocessGuidance() {
        String xml = agentXml("", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%1$s">
                  <outgoing>toFork</outgoing>
                </serviceTask>
                <sequenceFlow id="toFork" sourceRef="toolA" targetRef="forkGw"/>
                <parallelGateway id="forkGw">
                  <incoming>toFork</incoming>
                  <outgoing>toB1</outgoing>
                  <outgoing>toB2</outgoing>
                </parallelGateway>
                <sequenceFlow id="toB1" sourceRef="forkGw" targetRef="branch1"/>
                <sequenceFlow id="toB2" sourceRef="forkGw" targetRef="branch2"/>
                <serviceTask id="branch1" name="Branch 1" camunda:class="%1$s"><incoming>toB1</incoming></serviceTask>
                <serviceTask id="branch2" name="Branch 2" camunda:class="%1$s"><incoming>toB2</incoming></serviceTask>
                """.formatted(RECORDING_DELEGATE));

        Exception ex = assertThrows(Exception.class, () -> deploy(xml));
        assertTrue(ex instanceof BpmnParseException || ex instanceof ProcessEngineException);
        assertTrue(ex.getMessage().contains("parallelGateway"));
        assertTrue(ex.getMessage().contains("embedded subprocess"));
    }

    @Test
    void deployWithInclusiveGatewayInToolPath_failsWithEmbeddedSubprocessGuidance() {
        String xml = agentXml("", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%1$s">
                  <outgoing>toIncl</outgoing>
                </serviceTask>
                <sequenceFlow id="toIncl" sourceRef="toolA" targetRef="inclGw"/>
                <inclusiveGateway id="inclGw">
                  <incoming>toIncl</incoming>
                  <outgoing>toB1</outgoing>
                  <outgoing>toB2</outgoing>
                </inclusiveGateway>
                <sequenceFlow id="toB1" sourceRef="inclGw" targetRef="branch1"/>
                <sequenceFlow id="toB2" sourceRef="inclGw" targetRef="branch2"/>
                <serviceTask id="branch1" name="Branch 1" camunda:class="%1$s"><incoming>toB1</incoming></serviceTask>
                <serviceTask id="branch2" name="Branch 2" camunda:class="%1$s"><incoming>toB2</incoming></serviceTask>
                """.formatted(RECORDING_DELEGATE));

        Exception ex = assertThrows(Exception.class, () -> deploy(xml));
        assertTrue(ex instanceof BpmnParseException || ex instanceof ProcessEngineException);
        assertTrue(ex.getMessage().contains("inclusiveGateway"));
        assertTrue(ex.getMessage().contains("embedded subprocess"));
    }

    @Test
    void deployWithMultipleUnconditionalOutgoingFlows_failsWithEmbeddedSubprocessGuidance() {
        String xml = agentXml("", "", """
                <serviceTask id="toolA" name="Tool A" camunda:class="%1$s">
                  <outgoing>toB1</outgoing>
                  <outgoing>toB2</outgoing>
                </serviceTask>
                <sequenceFlow id="toB1" sourceRef="toolA" targetRef="branch1"/>
                <sequenceFlow id="toB2" sourceRef="toolA" targetRef="branch2"/>
                <serviceTask id="branch1" name="Branch 1" camunda:class="%1$s"><incoming>toB1</incoming></serviceTask>
                <serviceTask id="branch2" name="Branch 2" camunda:class="%1$s"><incoming>toB2</incoming></serviceTask>
                """.formatted(RECORDING_DELEGATE));

        Exception ex = assertThrows(Exception.class, () -> deploy(xml));
        assertTrue(ex instanceof BpmnParseException || ex instanceof ProcessEngineException);
        assertTrue(ex.getMessage().contains("multiple outgoing sequence flows"));
        assertTrue(ex.getMessage().contains("embedded subprocess"));
    }

    @Test
    void deployWithNonInterruptingBoundaryEvent_failsWithEmbeddedSubprocessGuidance() {
        String xml = agentXml("", "", """
                <userTask id="toolA" name="Tool A"/>
                <boundaryEvent id="nonIntTimer" attachedToRef="toolA" cancelActivity="false">
                  <outgoing>toNotify</outgoing>
                  <timerEventDefinition>
                    <timeDuration>PT1M</timeDuration>
                  </timerEventDefinition>
                </boundaryEvent>
                <sequenceFlow id="toNotify" sourceRef="nonIntTimer" targetRef="notifyTask"/>
                <serviceTask id="notifyTask" name="Notify" camunda:class="%s">
                  <incoming>toNotify</incoming>
                </serviceTask>
                """.formatted(RECORDING_DELEGATE));

        Exception ex = assertThrows(Exception.class, () -> deploy(xml));
        assertTrue(ex instanceof BpmnParseException || ex instanceof ProcessEngineException);
        assertTrue(ex.getMessage().contains("non-interrupting boundary event"));
        assertTrue(ex.getMessage().contains("embedded subprocess"));
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private void deploy(String bpmnXml) {
        deploymentId = repositoryService.createDeployment()
                .addString("agent-fragment-test.bpmn", bpmnXml)
                .deploy()
                .getId();
    }

    private List<Job> jobsFor(ProcessInstance pi) {
        return managementService.createJobQuery().processInstanceId(pi.getId()).list();
    }

    private List<Job> jobsFor(ProcessInstance pi, String activityId) {
        return managementService.createJobQuery()
                .processInstanceId(pi.getId())
                .activityId(activityId)
                .list();
    }

    private void executeNextJob(ProcessInstance pi) {
        List<Job> jobs = jobsFor(pi);
        assertTrue(!jobs.isEmpty(), "Expected at least one executable job");
        managementService.executeJob(jobs.get(0).getId());
    }

    private void assertProcessEnded(ProcessInstance pi) {
        assertNull(
                runtimeService.createProcessInstanceQuery().processInstanceId(pi.getId()).singleResult(),
                "Process instance should have ended");
    }

    private void assertProcessRunning(ProcessInstance pi) {
        assertNotNull(
                runtimeService.createProcessInstanceQuery().processInstanceId(pi.getId()).singleResult(),
                "Process instance should still be running");
    }

    private static LlmResponse doneResponse() {
        return new LlmResponse("", List.of(),
                List.of(ConversationEntry.assistant("", List.of())));
    }

    private static LlmResponse toolCallResponse(String toolCallId, String toolId) {
        List<ToolCallRequest> toolCalls = List.of(new ToolCallRequest(toolCallId, toolId));
        return new LlmResponse(null, toolCalls,
                List.of(ConversationEntry.assistant(null, toolCalls)));
    }

    private static LlmResponse parallelToolCallResponse(ToolCallRequest... requests) {
        List<ToolCallRequest> toolCalls = List.of(requests);
        return new LlmResponse(null, toolCalls,
                List.of(ConversationEntry.assistant(null, toolCalls)));
    }

    private static String agentXml(String adHocAttributes, String completionConditionXml, String bodyXml) {
        String attrs = adHocAttributes.isBlank() ? "" : " " + adHocAttributes;
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  xmlns:camunda="http://camunda.org/schema/1.0/bpmn"
                  xmlns:fluxnova="http://fluxnova.finos.org/schema/1.0/bpmn"
                  xmlns:agent="http://fluxnova.finos.org/schema/1.0/ai/agent"
                  targetNamespace="http://test">
                  <process id="%s" isExecutable="true">
                    <startEvent id="start"><outgoing>toAgent</outgoing></startEvent>
                    <sequenceFlow id="toAgent" sourceRef="start" targetRef="%s"/>
                    <adHocSubProcess id="%s" ordering="Parallel"%s>
                      <extensionElements>
                        <agent:config provider="test" model="test-model"
                          systemPrompt="You are a test agent."/>
                      </extensionElements>
                      <incoming>toAgent</incoming>
                      <outgoing>toEnd</outgoing>
                %s
                %s
                    </adHocSubProcess>
                    <sequenceFlow id="toEnd" sourceRef="%s" targetRef="end"/>
                    <endEvent id="end"><incoming>toEnd</incoming></endEvent>
                  </process>
                </definitions>
                """.formatted(PROCESS_KEY, AD_HOC_ID, AD_HOC_ID, attrs, bodyXml, completionConditionXml, AD_HOC_ID);
    }

    public static class RecordingDelegate implements JavaDelegate {

        @Override
        @SuppressWarnings("unchecked")
        public void execute(DelegateExecution execution) {
            String activityId = execution.getCurrentActivityId();
            Object raw = execution.getVariable("executedActivities");
            List<String> executed = raw instanceof List<?> list
                    ? new ArrayList<>((List<String>) list)
                    : new ArrayList<>();
            executed.add(activityId);
            execution.setVariable("executedActivities", executed);

            Object loopCount = execution.getVariable("loopIterations");
            if (loopCount instanceof Integer count && "loopStep".equals(activityId)) {
                execution.setVariable("loopIterations", count + 1);
            }
        }
    }

    public static class FailingDelegate implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            throw new BpmnError("TOOL_ERR", "Simulated failure");
        }
    }
}
