package org.finos.fluxnova.bpm.engine.ai.a2a.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.finos.fluxnova.bpm.engine.ManagementService;
import org.finos.fluxnova.bpm.engine.ProcessEngine;
import org.finos.fluxnova.bpm.engine.ProcessEngineConfiguration;
import org.finos.fluxnova.bpm.engine.RuntimeService;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardPrefetcher;
import org.finos.fluxnova.bpm.engine.ai.a2a.engine.A2aRemoteCallExecutor;
import org.finos.fluxnova.bpm.engine.ai.a2a.engine.A2aRemoteCallPlugin;
import org.finos.fluxnova.bpm.engine.ai.a2a.service.A2aInvocationService;
import org.finos.fluxnova.bpm.engine.delegate.DelegateExecution;
import org.finos.fluxnova.bpm.engine.delegate.ExecutionListener;
import org.finos.fluxnova.bpm.engine.delegate.JavaDelegate;
import org.finos.fluxnova.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.finos.fluxnova.bpm.engine.runtime.Execution;
import org.finos.fluxnova.bpm.engine.runtime.Job;
import org.finos.fluxnova.bpm.engine.runtime.ProcessInstance;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs {@code a2a-remote} service tasks on a real in-memory engine against a WireMock agent.
 *
 * <p>Covers the engine semantics of the wait-state design: the remote call is made after
 * the starting transaction commits, the activity completes through the normal engine path
 * (result variable, output mapping, error boundary event), calls of one process instance run
 * in parallel, a rollback never calls the agent, and a failure after the activity retries
 * only the completion, not the remote call. It also covers the contract with the agentic
 * subprocess ({@code _agentToolCallId}, {@code _agentToolArguments}, {@code _agentToolError}),
 * driving the ad-hoc subprocess exactly as the orchestrator does.
 */
public class A2aRemoteCallEngineIntegrationTest {

    private static final String A2A_NS = "http://fluxnova.finos.org/schema/1.0/ai/a2a-remote";
    private static final String CAMUNDA_NS = "http://camunda.org/schema/1.0/bpmn";

    private static WireMockServer wireMock;

    private ProcessEngine engine;
    private RuntimeService runtimeService;
    private ManagementService managementService;
    private A2aRemoteCallExecutor callExecutor;

    @BeforeAll
    static void startWireMock() {
        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMock.start();
    }

    @AfterAll
    static void stopWireMock() {
        wireMock.stop();
    }

    @BeforeEach
    void setUpEngine() {
        wireMock.resetAll();
        ToolEndRecorder.ENDED.clear();
        ThrowingDelegate.A2A_STARTED_BEFORE_THROW.set(false);
        A2aStartFlag.STARTED.set(false);

        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(5000);
        callExecutor = new A2aRemoteCallExecutor(
                new A2aInvocationService(RestClient.builder().requestFactory(factory).build()), 4);

        StandaloneInMemProcessEngineConfiguration config = new StandaloneInMemProcessEngineConfiguration();
        config.setJdbcUrl("jdbc:h2:mem:a2a-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        config.setDatabaseSchemaUpdate(ProcessEngineConfiguration.DB_SCHEMA_UPDATE_CREATE_DROP);
        config.setJobExecutorActivate(false);
        config.setProcessEngineName("a2a-" + UUID.randomUUID());
        config.getProcessEnginePlugins().add(new A2aRemoteCallPlugin(callExecutor, AgentCardPrefetcher.NONE));
        engine = config.buildProcessEngine();
        runtimeService = engine.getRuntimeService();
        managementService = engine.getManagementService();
    }

    @AfterEach
    void tearDownEngine() {
        callExecutor.close();
        engine.close();
    }

    // ========================================================================
    // Standalone service task
    // ========================================================================

    @Nested
    @DisplayName("Standalone a2a-remote task")
    class Standalone {

        @Test
        @DisplayName("calls the agent after commit and stores the response in <activityId>Result")
        void successStoresDefaultResultVariable() {
            stubAgent("/agent", "AML check passed for C-1");
            deploy(process("standalone",
                    a2aTask("callAgent", "${agentUrl}", "Check customer ${caseId}", null, "")
                            + "<userTask id='review'/>",
                    "start->callAgent->review"));

            ProcessInstance pi = runtimeService.startProcessInstanceByKey("standalone",
                    Map.of("agentUrl", wireMock.baseUrl() + "/agent", "caseId", "C-1"));

            // The activity waits; the call result comes back through a completion job.
            assertEquals(List.of("callAgent"), activeActivities(pi));
            executeCompletionJobs(1);

            assertEquals("AML check passed for C-1", runtimeService.getVariable(pi.getId(), "callAgentResult"));
            assertEquals(List.of("review"), activeActivities(pi));
            wireMock.verify(1, postRequestedFor(urlEqualTo("/agent"))
                    .withRequestBody(containing("Check customer C-1")));
        }

        @Test
        @DisplayName("uses the configured resultVariable and supports output mappings")
        void resultVariableAndOutputMapping() {
            stubAgent("/agent", "verdict: CLEAR");
            String io = "<camunda:inputOutput>"
                    + "<camunda:outputParameter name='mappedVerdict'>${amlVerdict}</camunda:outputParameter>"
                    + "</camunda:inputOutput>";
            deploy(process("mapped",
                    a2aTask("callAgent", wireMock.baseUrl() + "/agent", "Check", "amlVerdict", io)
                            + "<userTask id='review'/>",
                    "start->callAgent->review"));

            ProcessInstance pi = runtimeService.startProcessInstanceByKey("mapped");
            executeCompletionJobs(1);

            assertEquals("verdict: CLEAR", runtimeService.getVariable(pi.getId(), "mappedVerdict"));
            assertEquals(List.of("review"), activeActivities(pi));
        }

        @Test
        @DisplayName("propagates a failed call as BPMN error to an error boundary event")
        void failureIsCatchableByErrorBoundaryEvent() {
            wireMock.stubFor(post(urlEqualTo("/agent")).willReturn(aResponse().withStatus(500)));
            deploy(process("boundary",
                    a2aTask("callAgent", wireMock.baseUrl() + "/agent", "Check", null, "")
                            + "<boundaryEvent id='onError' attachedToRef='callAgent'>"
                            + "<errorEventDefinition errorRef='a2aError'/></boundaryEvent>"
                            + "<userTask id='review'/><userTask id='handleError'/>",
                    "start->callAgent->review", "onError->handleError")
                    .replace("<process ", "<error id='a2aError' errorCode='a2a-remote-call-error'/><process "));

            ProcessInstance pi = runtimeService.startProcessInstanceByKey("boundary");
            executeCompletionJobs(1);

            assertEquals(List.of("handleError"), activeActivities(pi));
        }

        @Test
        @DisplayName("never calls the agent when the starting transaction rolls back")
        void rollbackDoesNotCallTheAgent() throws Exception {
            stubAgent("/agent", "should not be called");
            deploy(process("rollback",
                    "<parallelGateway id='fork'/>"
                            + a2aTask("callAgent", wireMock.baseUrl() + "/agent", "Check", null,
                            "<camunda:executionListener event='start' class='" + A2aStartFlag.class.getName() + "'/>")
                            + "<serviceTask id='boom' camunda:class='" + ThrowingDelegate.class.getName() + "'/>"
                            + "<userTask id='review'/>",
                    "start->fork", "fork->callAgent->review", "fork->boom->end"));

            assertThrows(RuntimeException.class, () -> runtimeService.startProcessInstanceByKey("rollback"));

            assertTrue(ThrowingDelegate.A2A_STARTED_BEFORE_THROW.get(),
                    "the a2a-remote activity must have executed before the transaction failed");
            Thread.sleep(500);
            wireMock.verify(0, postRequestedFor(urlEqualTo("/agent")));
            assertEquals(0, managementService.createJobQuery().count());
        }

        @Test
        @DisplayName("retries only the completion, not the remote call, when the process fails after the task")
        void failureAfterTaskDoesNotRepeatTheCall() {
            stubAgent("/agent", "done");
            deploy(process("afterFailure",
                    a2aTask("callAgent", wireMock.baseUrl() + "/agent", "Check", null, "")
                            + "<serviceTask id='boom' camunda:class='" + ThrowingDelegate.class.getName() + "'/>",
                    "start->callAgent->boom->end"));

            runtimeService.startProcessInstanceByKey("afterFailure");
            Job job = waitForJobs(1).get(0);

            assertThrows(RuntimeException.class, () -> managementService.executeJob(job.getId()));
            assertThrows(RuntimeException.class, () -> managementService.executeJob(job.getId()));

            wireMock.verify(1, postRequestedFor(urlEqualTo("/agent")));
            Job retried = managementService.createJobQuery().jobId(job.getId()).singleResult();
            assertNotNull(retried, "the completion job is kept for retry / incident");
            assertTrue(retried.getRetries() < 3, "job retries must be decremented");
        }
    }

    // ========================================================================
    // As a tool of an agentic ad-hoc subprocess
    // ========================================================================

    @Nested
    @DisplayName("a2a-remote task as agent tool")
    class AgentTool {

        private String agenticProcess() {
            String recorder = "<camunda:executionListener event='end' class='" + ToolEndRecorder.class.getName() + "'/>";
            return process("agentic",
                    "<adHocSubProcess id='agents'>"
                            + a2aTask("agentA", wireMock.baseUrl() + "/a", null, null, recorder)
                            + a2aTask("agentB", wireMock.baseUrl() + "/b", null, null, recorder)
                            + "</adHocSubProcess><userTask id='review'/>",
                    "start->agents->review");
        }

        private void triggerAsOrchestrator(ProcessInstance pi, Map<String, Map<String, Object>> toolVariables) {
            Execution adHoc = runtimeService.createExecutionQuery()
                    .processInstanceId(pi.getId()).activityId("agents").singleResult();
            runtimeService.triggerAdHocActivities(adHoc.getId(), List.copyOf(toolVariables.keySet()), toolVariables);
        }

        private Map<String, Object> toolCall(String toolCallId, String prompt) {
            return Map.of("_agentToolCallId", toolCallId,
                    "_agentToolArguments", "{\"prompt\":\"" + prompt + "\"}");
        }

        @Test
        @DisplayName("runs the remote calls of one process instance in parallel, each exactly once")
        void parallelCallsWithinOneInstance() {
            stubAgent("/a", "answer A", 1500);
            stubAgent("/b", "answer B", 1500);
            deploy(agenticProcess());
            ProcessInstance pi = runtimeService.startProcessInstanceByKey("agentic");

            long start = System.currentTimeMillis();
            triggerAsOrchestrator(pi, Map.of("agentA", toolCall("call-1", "ask A"),
                    "agentB", toolCall("call-2", "ask B")));
            waitForJobs(2);
            long elapsed = System.currentTimeMillis() - start;

            assertTrue(elapsed < 2800, "two 1.5s calls must overlap, took " + elapsed + "ms");
            executeCompletionJobs(2);

            assertEquals(Map.of("call-1", "ok", "call-2", "ok"), ToolEndRecorder.ENDED);
            assertEquals("answer A", runtimeService.getVariable(pi.getId(), "agentAResult"));
            assertEquals("answer B", runtimeService.getVariable(pi.getId(), "agentBResult"));
            wireMock.verify(1, postRequestedFor(urlEqualTo("/a")).withRequestBody(containing("ask A")));
            wireMock.verify(1, postRequestedFor(urlEqualTo("/b")).withRequestBody(containing("ask B")));
        }

        @Test
        @DisplayName("reports a failed call to the LLM through _agentToolError instead of a BPMN error")
        void failureIsReportedAsToolError() {
            wireMock.stubFor(post(urlEqualTo("/a")).willReturn(aResponse().withStatus(500)));
            deploy(agenticProcess());
            ProcessInstance pi = runtimeService.startProcessInstanceByKey("agentic");

            triggerAsOrchestrator(pi, Map.of("agentA", toolCall("call-1", "ask A")));
            executeCompletionJobs(1);

            String recorded = ToolEndRecorder.ENDED.get("call-1");
            assertNotNull(recorded);
            assertTrue(recorded.startsWith("error: HTTP error invoking A2A agent"), recorded);
            assertEquals(0, runtimeService.createIncidentQuery().count());
        }

        @Test
        @DisplayName("reports a missing prompt as tool error without calling the agent")
        void missingPromptIsReportedAsToolError() {
            deploy(agenticProcess());
            ProcessInstance pi = runtimeService.startProcessInstanceByKey("agentic");

            triggerAsOrchestrator(pi, Map.of("agentA", Map.of("_agentToolCallId", "call-1")));

            assertTrue(ToolEndRecorder.ENDED.get("call-1").contains("has no prompt"));
            wireMock.verify(0, postRequestedFor(urlEqualTo("/a")));
        }
    }

    // ========================================================================
    // Helpers
    // ========================================================================

    private void stubAgent(String path, String responseText) {
        stubAgent(path, responseText, 0);
    }

    private void stubAgent(String path, String responseText, int delayMillis) {
        String body = """
                {"jsonrpc":"2.0","id":"1","result":{"status":{"state":"completed"},
                 "artifacts":[{"parts":[{"kind":"text","text":"%s"}]}]}}
                """.formatted(responseText);
        wireMock.stubFor(post(urlEqualTo(path)).willReturn(aResponse()
                .withStatus(200).withHeader("Content-Type", "application/json")
                .withFixedDelay(delayMillis).withBody(body)));
    }

    private void deploy(String bpmnXml) {
        engine.getRepositoryService().createDeployment()
                .addString("process.bpmn", bpmnXml).deploy();
    }

    private List<String> activeActivities(ProcessInstance pi) {
        return runtimeService.getActiveActivityIds(pi.getId());
    }

    private List<Job> waitForJobs(int expected) {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            List<Job> jobs = managementService.createJobQuery().list();
            if (jobs.size() >= expected) {
                return jobs;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        fail("expected " + expected + " completion job(s), found "
                + managementService.createJobQuery().count());
        return List.of();
    }

    private void executeCompletionJobs(int expected) {
        for (Job job : waitForJobs(expected)) {
            managementService.executeJob(job.getId());
        }
    }

    /**
     * Builds a process: {@code start} and {@code end} events plus the given elements, wired by
     * flows written as {@code a->b->c}.
     */
    private static String process(String key, String elements, String... flows) {
        StringBuilder sequenceFlows = new StringBuilder();
        int counter = 0;
        for (String flow : flows) {
            String[] nodes = flow.split("->");
            for (int i = 0; i < nodes.length - 1; i++) {
                sequenceFlows.append("<sequenceFlow id='f").append(++counter)
                        .append("' sourceRef='").append(nodes[i])
                        .append("' targetRef='").append(nodes[i + 1]).append("'/>");
            }
        }
        boolean hasEnd = String.join(",", flows).contains("end");
        return ("<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL' "
                + "xmlns:camunda='" + CAMUNDA_NS + "' xmlns:a2a-remote='" + A2A_NS + "' "
                + "targetNamespace='test'>"
                + "<process id='" + key + "' isExecutable='true' camunda:historyTimeToLive='P1D'>"
                + "<startEvent id='start'/>" + elements + (hasEnd ? "<endEvent id='end'/>" : "")
                + sequenceFlows + "</process></definitions>").replace('\'', '"');
    }

    private static String a2aTask(String id, String url, String prompt, String resultVariable, String extra) {
        return "<serviceTask id='" + id + "' camunda:type='a2a-remote'><extensionElements>"
                + "<a2a-remote:config url='" + url + "' agent-ref='test-agent' name='" + id + "' description='d'"
                + (prompt != null ? " prompt='" + prompt + "'" : "")
                + (resultVariable != null ? " resultVariable='" + resultVariable + "'" : "")
                + "/>" + extra + "</extensionElements></serviceTask>";
    }

    /** Fails the transaction it runs in; records whether the a2a-remote task had started. */
    public static class ThrowingDelegate implements JavaDelegate {
        static final AtomicBoolean A2A_STARTED_BEFORE_THROW = new AtomicBoolean();

        @Override
        public void execute(DelegateExecution execution) {
            A2A_STARTED_BEFORE_THROW.set(A2aStartFlag.STARTED.get());
            throw new IllegalStateException("simulated failure");
        }
    }

    /** Records that the a2a-remote activity started. */
    public static class A2aStartFlag implements ExecutionListener {
        static final AtomicBoolean STARTED = new AtomicBoolean();

        @Override
        public void notify(DelegateExecution execution) {
            STARTED.set(true);
        }
    }

    /**
     * Mirrors what the orchestrator's completion listener reads when a tool activity ends:
     * the tool call id and the reported error, if any.
     */
    public static class ToolEndRecorder implements ExecutionListener {
        static final Map<String, String> ENDED = new ConcurrentHashMap<>();

        @Override
        public void notify(DelegateExecution execution) {
            String toolCallId = (String) execution.getVariable("_agentToolCallId");
            Object error = execution.getVariable("_agentToolError");
            ENDED.put(toolCallId, error == null ? "ok" : "error: " + error);
        }
    }
}
