package org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.engine;

import org.finos.fluxnova.bpm.engine.ActivityTypes;
import org.finos.fluxnova.bpm.engine.BpmnParseException;
import org.finos.fluxnova.bpm.engine.delegate.ExecutionListener;
import org.finos.fluxnova.bpm.engine.impl.bpmn.parser.BpmnParse;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.finos.fluxnova.bpm.engine.impl.pvm.PvmEvent;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityStartBehavior;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ScopeImpl;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.TransitionImpl;
import org.finos.fluxnova.bpm.engine.impl.util.xml.Element;
import org.finos.fluxnova.bpm.engine.shared.agent.AgentModelConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdHocAgentOrchestrationParseListenerTest {

    @Mock
    private AgentSubprocessEntryListener entryListener;
    @Mock
    private SubprocessToolCompletionListener completionListener;
    @Mock
    private Element element;
    @Mock
    private Element extensionElements;
    @Mock
    private Element agentConfigElement;
    @Mock
    private ScopeImpl scope;
    @Mock
    private ActivityImpl activity;
    @Mock
    private ActivityImpl childTool;
    @Mock
    private ActivityImpl childNonTool;
    @Mock
    private TransitionImpl incomingTransition;

    private AdHocAgentOrchestrationParseListener parseListener;

    @BeforeEach
    void setUp() {
        parseListener = new AdHocAgentOrchestrationParseListener(entryListener, completionListener);
        lenient().when(element.getTagName()).thenReturn(ActivityTypes.SUB_PROCESS_AD_HOC);
        lenient().when(element.attribute("id")).thenReturn("agentScope");
    }

    private void stubAgentConfig() {
        when(element.element("extensionElements")).thenReturn(extensionElements);
        when(extensionElements.elementNS(AgentModelConstants.AGENT_NS, "config"))
                .thenReturn(agentConfigElement);
    }

    private ActivityImpl mockStartableActivity(String id, String type) {
        ActivityImpl node = mock(ActivityImpl.class);
        lenient().when(node.getId()).thenReturn(id);
        lenient().when(node.getProperty("type")).thenReturn(type);
        lenient().when(node.getIncomingTransitions()).thenReturn(Collections.emptyList());
        lenient().when(node.getOutgoingTransitions()).thenReturn(Collections.emptyList());
        return node;
    }

    private ActivityImpl mockActivity(String id, String type) {
        ActivityImpl node = mock(ActivityImpl.class);
        lenient().when(node.getId()).thenReturn(id);
        lenient().when(node.getProperty("type")).thenReturn(type);
        lenient().when(node.getOutgoingTransitions()).thenReturn(Collections.emptyList());
        return node;
    }

    private TransitionImpl mockTransition(String id, ActivityImpl source, ActivityImpl destination) {
        TransitionImpl transition = mock(TransitionImpl.class);
        lenient().when(transition.getId()).thenReturn(id);
        lenient().when(transition.getSource()).thenReturn(source);
        lenient().when(transition.getDestination()).thenReturn(destination);
        return transition;
    }

    @Nested
    class NoAgentConfig {

        @Test
        void parseSubProcess_noExtensionElements_doesNothing() {
            when(element.element("extensionElements")).thenReturn(null);

            parseListener.parseSubProcess(element, scope, activity);

            verify(activity, never()).addBuiltInListener(anyString(), any(ExecutionListener.class));
        }

        @Test
        void parseSubProcess_noAgentConfig_doesNothing() {
            when(element.element("extensionElements")).thenReturn(extensionElements);
            when(extensionElements.elementNS(AgentModelConstants.AGENT_NS, "config"))
                    .thenReturn(null);

            parseListener.parseSubProcess(element, scope, activity);

            verify(activity, never()).addBuiltInListener(anyString(), any(ExecutionListener.class));
        }
    }

    @Nested
    class AutoCompleteValidation {

        @Test
        void parseSubProcess_whenFluxnovaAutoCompleteExplicitlyTrue_throwsBpmnParseException() {
            stubAgentConfig();
            when(element.attributeNS(BpmnParse.FLUXNOVA_BPMN_EXTENSIONS_NS, "autoComplete"))
                    .thenReturn("true");

            BpmnParseException ex = assertThrows(BpmnParseException.class,
                    () -> parseListener.parseSubProcess(element, scope, activity));
            assertTrue(ex.getMessage().contains("autoComplete"));
        }

        @Test
        void parseSubProcess_whenCamundaAutoCompleteExplicitlyTrue_throwsBpmnParseException() {
            stubAgentConfig();
            when(element.attributeNS(BpmnParse.FLUXNOVA_BPMN_EXTENSIONS_NS, "autoComplete"))
                    .thenReturn(null);
            when(element.attributeNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS, "autoComplete"))
                    .thenReturn("true");

            BpmnParseException ex = assertThrows(BpmnParseException.class,
                    () -> parseListener.parseSubProcess(element, scope, activity));
            assertTrue(ex.getMessage().contains("autoComplete"));
        }

        @Test
        void parseSubProcess_whenUnprefixedAutoCompleteExplicitlyTrue_throwsBpmnParseException() {
            stubAgentConfig();
            when(element.attribute("autoComplete")).thenReturn("true");

            BpmnParseException ex = assertThrows(BpmnParseException.class,
                    () -> parseListener.parseSubProcess(element, scope, activity));
            assertTrue(ex.getMessage().contains("autoComplete"));
        }

        @Test
        void parseSubProcess_whenAutoCompleteOmitted_succeedsEvenIfEngineDefaultPropertyIsTrue() {
            stubAgentConfig();
            lenient().when(activity.getProperty(BpmnParse.PROPERTYNAME_AD_HOC_AUTO_COMPLETE))
                    .thenReturn(Boolean.TRUE);
            when(activity.getActivities()).thenReturn(List.of());

            parseListener.parseSubProcess(element, scope, activity);

            ArgumentCaptor<AgentAdHocSubProcessActivityBehavior> behaviorCaptor =
                    ArgumentCaptor.forClass(AgentAdHocSubProcessActivityBehavior.class);
            verify(activity).setActivityBehavior(behaviorCaptor.capture());
            assertFalse(behaviorCaptor.getValue().isAutoCompleteEnabled(activity));
        }

        @Test
        void parseSubProcess_whenAutoCompleteExplicitlyFalse_succeeds() {
            stubAgentConfig();
            when(element.attributeNS(BpmnParse.FLUXNOVA_BPMN_EXTENSIONS_NS, "autoComplete"))
                    .thenReturn(null);
            when(element.attributeNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS, "autoComplete"))
                    .thenReturn("false");
            when(activity.getActivities()).thenReturn(List.of());

            parseListener.parseSubProcess(element, scope, activity);

            verify(activity).setActivityBehavior(any(AgentAdHocSubProcessActivityBehavior.class));
        }
    }

    @Nested
    class ListenerAndBehaviorRegistration {

        @Test
        void parseSubProcess_withAgentConfig_registersEntryListenerAndAgentAdHocBehavior() {
            stubAgentConfig();
            when(activity.getActivities()).thenReturn(List.of());

            parseListener.parseSubProcess(element, scope, activity);

            verify(activity).addBuiltInListener(PvmEvent.EVENTNAME_START, entryListener);
            ArgumentCaptor<AgentAdHocSubProcessActivityBehavior> behaviorCaptor =
                    ArgumentCaptor.forClass(AgentAdHocSubProcessActivityBehavior.class);
            verify(activity).setActivityBehavior(behaviorCaptor.capture());
            assertInstanceOf(AgentAdHocSubProcessActivityBehavior.class, behaviorCaptor.getValue());
        }

        @Test
        void parseSubProcess_doesNotAttachListenersToChildActivities() {
            stubAgentConfig();

            when(childTool.getProperty("type")).thenReturn(ActivityTypes.TASK_SERVICE);
            when(childTool.getId()).thenReturn("childTool");
            when(childTool.getIncomingTransitions()).thenReturn(Collections.emptyList());
            when(childTool.getOutgoingTransitions()).thenReturn(Collections.emptyList());
            when(activity.getActivities()).thenReturn(List.of(childTool));

            parseListener.parseSubProcess(element, scope, activity);

            verify(childTool, never()).addBuiltInListener(anyString(), any(ExecutionListener.class));
            verify(activity).setActivityBehavior(any(AgentAdHocSubProcessActivityBehavior.class));
        }

        @Test
        void parseSubProcess_nonTriggerableChild_noListenersRegistered() {
            stubAgentConfig();

            when(childNonTool.getProperty("type")).thenReturn(ActivityTypes.TASK_SERVICE);
            when(incomingTransition.getSource()).thenReturn(childTool);
            when(childTool.getId()).thenReturn("childTool");
            when(activity.findActivity("childTool")).thenReturn(childTool);
            when(childNonTool.getIncomingTransitions()).thenReturn(List.of(incomingTransition));
            when(activity.getActivities()).thenReturn(List.of(childNonTool));

            parseListener.parseSubProcess(element, scope, activity);

            verify(childNonTool, never()).addBuiltInListener(anyString(),
                    any(ExecutionListener.class));
        }
    }

    @Nested
    class ForkValidation {

        @Test
        void parseSubProcess_parallelGatewayInToolPath_throwsBpmnParseException() {
            stubAgentConfig();
            ActivityImpl tool = mockStartableActivity("toolA", ActivityTypes.TASK_SERVICE);
            ActivityImpl parallelGw = mockActivity("forkGw", ActivityTypes.GATEWAY_PARALLEL);
            TransitionImpl toFork = mockTransition("toFork", tool, parallelGw);
            when(tool.getOutgoingTransitions()).thenReturn(List.of(toFork));
            when(activity.getActivities()).thenReturn(List.of(tool, parallelGw));

            BpmnParseException ex = assertThrows(BpmnParseException.class,
                    () -> parseListener.parseSubProcess(element, scope, activity));
            assertTrue(ex.getMessage().contains("parallelGateway"));
            assertTrue(ex.getMessage().contains("embedded subprocess"));
        }

        @Test
        void parseSubProcess_inclusiveGatewayInToolPath_throwsBpmnParseException() {
            stubAgentConfig();
            ActivityImpl tool = mockStartableActivity("toolA", ActivityTypes.TASK_SERVICE);
            ActivityImpl inclusiveGw = mockActivity("inclGw", ActivityTypes.GATEWAY_INCLUSIVE);
            TransitionImpl toGw = mockTransition("toGw", tool, inclusiveGw);
            when(tool.getOutgoingTransitions()).thenReturn(List.of(toGw));
            when(activity.getActivities()).thenReturn(List.of(tool, inclusiveGw));

            BpmnParseException ex = assertThrows(BpmnParseException.class,
                    () -> parseListener.parseSubProcess(element, scope, activity));
            assertTrue(ex.getMessage().contains("inclusiveGateway"));
            assertTrue(ex.getMessage().contains("embedded subprocess"));
        }

        @Test
        void parseSubProcess_multipleUnconditionalOutgoingFlows_throwsBpmnParseException() {
            stubAgentConfig();
            ActivityImpl tool = mockStartableActivity("toolA", ActivityTypes.TASK_SERVICE);
            ActivityImpl branch1 = mockActivity("branch1", ActivityTypes.TASK_SERVICE);
            ActivityImpl branch2 = mockActivity("branch2", ActivityTypes.TASK_SERVICE);
            TransitionImpl f1 = mockTransition("f1", tool, branch1);
            TransitionImpl f2 = mockTransition("f2", tool, branch2);
            when(tool.getOutgoingTransitions()).thenReturn(List.of(f1, f2));
            when(activity.getActivities()).thenReturn(List.of(tool, branch1, branch2));

            BpmnParseException ex = assertThrows(BpmnParseException.class,
                    () -> parseListener.parseSubProcess(element, scope, activity));
            assertTrue(ex.getMessage().contains("multiple outgoing sequence flows"));
            assertTrue(ex.getMessage().contains("embedded subprocess"));
        }

        @Test
        void parseSubProcess_nonInterruptingBoundaryEvent_throwsBpmnParseException() {
            stubAgentConfig();
            ActivityImpl tool = mockStartableActivity("toolA", ActivityTypes.TASK_SERVICE);
            ActivityImpl boundary = mockActivity("nonIntTimer", ActivityTypes.BOUNDARY_TIMER);
            when(boundary.getEventScope()).thenReturn(tool);
            when(boundary.getActivityStartBehavior())
                    .thenReturn(ActivityStartBehavior.CONCURRENT_IN_FLOW_SCOPE);
            when(activity.getActivities()).thenReturn(List.of(tool, boundary));

            BpmnParseException ex = assertThrows(BpmnParseException.class,
                    () -> parseListener.parseSubProcess(element, scope, activity));
            assertTrue(ex.getMessage().contains("non-interrupting boundary event"));
            assertTrue(ex.getMessage().contains("embedded subprocess"));
        }

        @Test
        void parseSubProcess_forkDownstreamOfInterruptingBoundaryEvent_throwsBpmnParseException() {
            stubAgentConfig();
            ActivityImpl tool = mockStartableActivity("toolA", ActivityTypes.TASK_SERVICE);
            ActivityImpl boundary = mockActivity("errBoundary", ActivityTypes.BOUNDARY_ERROR);
            ActivityImpl parallelGw = mockActivity("recoveryFork", ActivityTypes.GATEWAY_PARALLEL);
            when(boundary.getEventScope()).thenReturn(tool);
            when(boundary.getActivityStartBehavior())
                    .thenReturn(ActivityStartBehavior.CANCEL_EVENT_SCOPE);
            TransitionImpl toFork = mockTransition("toFork", boundary, parallelGw);
            when(boundary.getOutgoingTransitions()).thenReturn(List.of(toFork));
            when(activity.getActivities()).thenReturn(List.of(tool, boundary, parallelGw));

            BpmnParseException ex = assertThrows(BpmnParseException.class,
                    () -> parseListener.parseSubProcess(element, scope, activity));
            assertTrue(ex.getMessage().contains("parallelGateway"));
            assertTrue(ex.getMessage().contains("embedded subprocess"));
        }

        @Test
        void parseSubProcess_exclusiveGatewayAndLoop_succeeds() {
            stubAgentConfig();
            ActivityImpl tool = mockStartableActivity("toolA", ActivityTypes.TASK_SERVICE);
            ActivityImpl loopStep = mockActivity("loopStep", ActivityTypes.TASK_SERVICE);
            ActivityImpl xorGw = mockActivity("xorGw", ActivityTypes.GATEWAY_EXCLUSIVE);
            ActivityImpl finalStep = mockActivity("finalStep", ActivityTypes.TASK_SERVICE);

            TransitionImpl toLoop = mockTransition("toLoop", tool, loopStep);
            TransitionImpl toGw = mockTransition("toGw", loopStep, xorGw);
            TransitionImpl loopBack = mockTransition("loopBack", xorGw, loopStep);
            TransitionImpl toFinal = mockTransition("toFinal", xorGw, finalStep);

            when(tool.getOutgoingTransitions()).thenReturn(List.of(toLoop));
            when(loopStep.getOutgoingTransitions()).thenReturn(List.of(toGw));
            when(xorGw.getOutgoingTransitions()).thenReturn(List.of(loopBack, toFinal));
            when(activity.getActivities()).thenReturn(List.of(tool, loopStep, xorGw, finalStep));

            parseListener.parseSubProcess(element, scope, activity);

            verify(activity).setActivityBehavior(any(AgentAdHocSubProcessActivityBehavior.class));
        }

        @Test
        void parseSubProcess_singleConditionalPlusDefaultOutgoingFlow_succeeds() {
            stubAgentConfig();
            ActivityImpl tool = mockStartableActivity("toolA", ActivityTypes.TASK_SERVICE);
            ActivityImpl branchA = mockActivity("branchA", ActivityTypes.TASK_SERVICE);
            ActivityImpl branchDefault = mockActivity("branchDefault", ActivityTypes.TASK_SERVICE);
            TransitionImpl condFlow = mockTransition("condFlow", tool, branchA);
            TransitionImpl defaultFlow = mockTransition("defaultFlow", tool, branchDefault);

            when(tool.getProperty("default")).thenReturn("defaultFlow");
            when(tool.getOutgoingTransitions()).thenReturn(List.of(condFlow, defaultFlow));
            when(activity.getActivities()).thenReturn(List.of(tool, branchA, branchDefault));

            parseListener.parseSubProcess(element, scope, activity);

            verify(activity).setActivityBehavior(any(AgentAdHocSubProcessActivityBehavior.class));
        }

        @Test
        void parseSubProcess_embeddedSubProcessWithInternalParallelGateway_succeeds() {
            stubAgentConfig();
            ActivityImpl embeddedSub = mockStartableActivity("parallelTool", ActivityTypes.SUB_PROCESS);
            ActivityImpl innerFork = mockActivity("innerFork", ActivityTypes.GATEWAY_PARALLEL);
            lenient().when(embeddedSub.getActivities()).thenReturn(List.of(innerFork));
            when(activity.getActivities()).thenReturn(List.of(embeddedSub));

            parseListener.parseSubProcess(element, scope, activity);

            verify(activity).setActivityBehavior(any(AgentAdHocSubProcessActivityBehavior.class));
        }
    }

    @Nested
    class BehaviorExecution {

        @Test
        void isAutoCompleteEnabled_alwaysReturnsFalse() {
            AgentAdHocSubProcessActivityBehavior behavior =
                    new AgentAdHocSubProcessActivityBehavior(completionListener);
            ActivityImpl adHoc = mock(ActivityImpl.class);
            lenient().when(adHoc.getProperty(BpmnParse.PROPERTYNAME_AD_HOC_AUTO_COMPLETE))
                    .thenReturn(Boolean.TRUE);

            assertFalse(behavior.isAutoCompleteEnabled(adHoc));
        }

        @Test
        void concurrentChildExecutionEnded_notifiesCompletionListenerBeforeRemovingExecution() {
            AgentAdHocSubProcessActivityBehavior behavior =
                    new AgentAdHocSubProcessActivityBehavior(completionListener);

            ExecutionEntity scopeExec = mock(ExecutionEntity.class);
            ExecutionEntity endedExec = mock(ExecutionEntity.class);

            behavior.concurrentChildExecutionEnded(scopeExec, endedExec);

            InOrder inOrder = inOrder(completionListener, endedExec);
            inOrder.verify(completionListener).notify(endedExec);
            inOrder.verify(endedExec).remove();
        }
    }
}
