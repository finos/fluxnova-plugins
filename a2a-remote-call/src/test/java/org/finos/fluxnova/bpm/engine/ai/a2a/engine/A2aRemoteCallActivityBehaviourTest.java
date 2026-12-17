package org.finos.fluxnova.bpm.engine.ai.a2a.engine;

import net.jqwik.api.*;
import org.finos.fluxnova.bpm.engine.ai.a2a.auth.A2aAuthenticationException;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aInvocationResult;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aRemoteCallConfig;
import org.finos.fluxnova.bpm.engine.ai.a2a.service.A2aInvocationService;
import org.finos.fluxnova.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.finos.fluxnova.bpm.engine.impl.context.Context;
import org.finos.fluxnova.bpm.engine.impl.el.Expression;
import org.finos.fluxnova.bpm.engine.impl.el.ExpressionManager;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link A2aRemoteCallActivityBehaviour}, {@link A2aCallOutcome} and the call
 * mapping of {@link A2aRemoteCallExecutor}. The end-to-end engine behaviour (wait state,
 * completion job, BPMN errors, parallel calls, rollback) is covered by
 * {@code A2aRemoteCallEngineIntegrationTest}.
 */
class A2aRemoteCallActivityBehaviourTest {

    // ========================================================================
    // execute(): resolves expressions and schedules the call, never calls the agent itself
    // ========================================================================

    @Property(tries = 50)
    void executeResolvesExpressionsAndSchedulesCallAfterCommit(
            @ForAll("identifiers") String urlVariable,
            @ForAll("identifiers") String promptVariable,
            @ForAll("resolvedValues") String resolvedUrl,
            @ForAll("resolvedValues") String resolvedPrompt) throws Exception {
        Assume.that(!urlVariable.equals(promptVariable));
        String urlExpression = "${" + urlVariable + "}";
        String promptExpression = "${" + promptVariable + "}";

        A2aRemoteCallExecutor callExecutor = mock(A2aRemoteCallExecutor.class);
        A2aRemoteCallActivityBehaviour behaviour = new A2aRemoteCallActivityBehaviour(callExecutor);
        ExecutionEntity execution = standaloneExecution(
                new A2aRemoteCallConfig(urlExpression, promptExpression, "n", "d", "ref"));
        ProcessEngineConfigurationImpl engineConfig = mock(ProcessEngineConfigurationImpl.class);
        ExpressionManager expressionManager = mock(ExpressionManager.class);
        when(engineConfig.getExpressionManager()).thenReturn(expressionManager);
        stubExpression(expressionManager, urlExpression, execution, resolvedUrl);
        stubExpression(expressionManager, promptExpression, execution, resolvedPrompt);

        try (MockedStatic<Context> context = Mockito.mockStatic(Context.class)) {
            context.when(Context::getProcessEngineConfiguration).thenReturn(engineConfig);
            behaviour.execute(execution);
        }

        ArgumentCaptor<A2aCallRequest> request = ArgumentCaptor.forClass(A2aCallRequest.class);
        verify(callExecutor).callAfterCommit(request.capture());
        assertEquals(new A2aCallRequest("exec-1", "act-inst-1", "task1", resolvedUrl, resolvedPrompt, "ref"),
                request.getValue());
        verify(execution, never()).setVariable(any(), any());
    }

    @Test
    void agentToolCall_promptFromToolArgumentsWinsOverConfiguredPrompt() throws Exception {
        A2aRemoteCallExecutor callExecutor = mock(A2aRemoteCallExecutor.class);
        ExecutionEntity execution = standaloneExecution(
                new A2aRemoteCallConfig("http://host/agent", "configured prompt", "n", "d"));
        when(execution.getVariable("_agentToolCallId")).thenReturn("call-1");
        when(execution.getVariable("_agentToolArguments")).thenReturn("{\"prompt\":\"from the LLM\"}");

        new A2aRemoteCallActivityBehaviour(callExecutor).execute(execution);

        ArgumentCaptor<A2aCallRequest> request = ArgumentCaptor.forClass(A2aCallRequest.class);
        verify(callExecutor).callAfterCommit(request.capture());
        assertEquals("from the LLM", request.getValue().prompt());
        assertEquals("http://host/agent", request.getValue().url());
    }

    @Test
    void agentToolCall_withoutPromptArgument_usesConfiguredPrompt() throws Exception {
        A2aRemoteCallExecutor callExecutor = mock(A2aRemoteCallExecutor.class);
        ExecutionEntity execution = standaloneExecution(
                new A2aRemoteCallConfig("http://host/agent", "configured prompt", "n", "d"));
        when(execution.getVariable("_agentToolCallId")).thenReturn("call-1");
        when(execution.getVariable("_agentToolArguments")).thenReturn("not json");

        new A2aRemoteCallActivityBehaviour(callExecutor).execute(execution);

        ArgumentCaptor<A2aCallRequest> request = ArgumentCaptor.forClass(A2aCallRequest.class);
        verify(callExecutor).callAfterCommit(request.capture());
        assertEquals("configured prompt", request.getValue().prompt());
    }

    @Test
    void missingConfig_isAnInvariantViolation() {
        A2aRemoteCallActivityBehaviour behaviour = new A2aRemoteCallActivityBehaviour(mock(A2aRemoteCallExecutor.class));
        ExecutionEntity execution = mock(ExecutionEntity.class);
        ActivityImpl activity = mock(ActivityImpl.class);
        when(execution.getActivity()).thenReturn(activity);
        when(activity.getId()).thenReturn("task1");

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> behaviour.execute(execution));
        assertTrue(e.getMessage().contains("task1"));
    }

    @Test
    void promptFromArguments_readsOnlyAStringPrompt() {
        assertEquals("hi", A2aRemoteCallActivityBehaviour.promptFromArguments("{\"prompt\":\"hi\"}"));
        assertNull(A2aRemoteCallActivityBehaviour.promptFromArguments("{\"prompt\":42}"));
        assertNull(A2aRemoteCallActivityBehaviour.promptFromArguments("{\"other\":\"x\"}"));
        assertNull(A2aRemoteCallActivityBehaviour.promptFromArguments("[1,2]"));
        assertNull(A2aRemoteCallActivityBehaviour.promptFromArguments("not json"));
        assertNull(A2aRemoteCallActivityBehaviour.promptFromArguments(""));
        assertNull(A2aRemoteCallActivityBehaviour.promptFromArguments(null));
    }

    // ========================================================================
    // A2aCallOutcome transport
    // ========================================================================

    @Property(tries = 100)
    void outcomeSurvivesSerialisation(@ForAll boolean success,
                                      @ForAll("anyTexts") String responseText,
                                      @ForAll("anyTexts") String errorMessage) {
        A2aCallOutcome outcome = success
                ? A2aCallOutcome.success(responseText)
                : A2aCallOutcome.failure(A2aRemoteCallExecutor.ERROR_CODE, errorMessage);

        assertEquals(outcome, A2aCallOutcome.fromBytes(outcome.toBytes()));
    }

    @Test
    void outcomeSerialisation_keepsLongResponses() {
        String longResponse = "x".repeat(20_000);

        assertEquals(longResponse,
                A2aCallOutcome.fromBytes(A2aCallOutcome.success(longResponse).toBytes()).responseText());
    }

    // ========================================================================
    // A2aRemoteCallExecutor.invoke(): result mapping
    // ========================================================================

    @Test
    void invoke_mapsSuccessFailureAuthAndUnexpectedErrors() {
        A2aInvocationService service = mock(A2aInvocationService.class);
        A2aRemoteCallExecutor executor = new A2aRemoteCallExecutor(service, mock(ExecutorService.class));
        A2aCallRequest request = new A2aCallRequest("e", "ai", "task1", "http://host", "p", "ref");

        // the activity instance id ("ai") is sent as the A2A messageId
        when(service.invoke("http://host", "p", "ref", "ai")).thenReturn(A2aInvocationResult.success("ok"));
        assertEquals(A2aCallOutcome.success("ok"), executor.invoke(request));

        when(service.invoke("http://host", "p", "ref", "ai")).thenReturn(A2aInvocationResult.failure("boom"));
        assertEquals(A2aCallOutcome.failure("a2a-remote-call-error", "boom"), executor.invoke(request));

        when(service.invoke("http://host", "p", "ref", "ai")).thenThrow(new A2aAuthenticationException(401, "denied"));
        A2aCallOutcome auth = executor.invoke(request);
        assertFalse(auth.success());
        assertEquals("a2a-auth-error", auth.errorCode());

        reset(service);
        when(service.invoke("http://host", "p", "ref", "ai")).thenThrow(new IllegalStateException("bug"));
        A2aCallOutcome unexpected = executor.invoke(request);
        assertEquals("a2a-remote-call-error", unexpected.errorCode());
        assertTrue(unexpected.errorMessage().contains("bug"));
    }

    // ========================================================================
    // Helpers and generators
    // ========================================================================

    private static ExecutionEntity standaloneExecution(A2aRemoteCallConfig config) {
        ExecutionEntity execution = mock(ExecutionEntity.class);
        ActivityImpl activity = mock(ActivityImpl.class);
        when(execution.getActivity()).thenReturn(activity);
        when(execution.getId()).thenReturn("exec-1");
        when(execution.getActivityInstanceId()).thenReturn("act-inst-1");
        when(activity.getId()).thenReturn("task1");
        when(activity.getProperty(A2aRemoteCallParseListener.CONFIG_PROPERTY_KEY)).thenReturn(config);
        return execution;
    }

    private static void stubExpression(ExpressionManager manager, String text, ExecutionEntity execution,
                                       String value) {
        Expression expression = mock(Expression.class);
        when(manager.createExpression(text)).thenReturn(expression);
        when(expression.getValue(execution)).thenReturn(value);
    }

    @Provide
    Arbitrary<String> identifiers() {
        return Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(20);
    }

    @Provide
    Arbitrary<String> resolvedValues() {
        return Arbitraries.strings().ofMinLength(1).ofMaxLength(100)
                .withCharRange('a', 'z').withCharRange('0', '9').withChars(':', '/', '.', '-', ' ')
                .filter(s -> !s.isBlank());
    }

    @Provide
    Arbitrary<String> anyTexts() {
        return Arbitraries.strings().ofMaxLength(200)
                .withCharRange(' ', '~').withChars('\n', '\t', 'é', 'ü', '中', '€')
                .injectNull(0.2);
    }
}
