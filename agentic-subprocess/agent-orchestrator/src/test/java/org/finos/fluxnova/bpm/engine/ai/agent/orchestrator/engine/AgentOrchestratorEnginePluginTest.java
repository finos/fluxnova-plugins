package org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.engine;

import org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.job.AgentOrchestrationJobHandler;
import org.finos.fluxnova.bpm.engine.impl.bpmn.parser.BpmnParseListener;
import org.finos.fluxnova.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.finos.fluxnova.bpm.engine.impl.jobexecutor.JobHandler;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AgentOrchestratorEnginePluginTest {

    @Mock
    private AdHocAgentOrchestrationParseListener parseListener;
    @Mock
    private AgentOrchestrationJobHandler jobHandler;
    @Mock
    private ProcessEngineConfigurationImpl processEngineConfiguration;

    @Nested
    class PreInit {

        @Captor
        ArgumentCaptor<List<BpmnParseListener>> captor;

        @Test
        void preInit_withExistingListeners_appendsParseListener() {
            BpmnParseListener existingListener = mock(BpmnParseListener.class);
            when(processEngineConfiguration.getCustomPostBPMNParseListeners())
                    .thenReturn(new ArrayList<>(List.of(existingListener)));

            AgentOrchestratorEnginePlugin plugin = new AgentOrchestratorEnginePlugin(parseListener, jobHandler);
            plugin.preInit(processEngineConfiguration);

            verify(processEngineConfiguration).setCustomPostBPMNParseListeners(captor.capture());
            List<BpmnParseListener> result = captor.getValue();

            assertEquals(2, result.size());
            assertSame(existingListener, result.get(0));
            assertSame(parseListener, result.get(1));
        }

        @Test
        void preInit_whenListIsNull_createsNewList() {
            when(processEngineConfiguration.getCustomPostBPMNParseListeners()).thenReturn(null);

            AgentOrchestratorEnginePlugin plugin = new AgentOrchestratorEnginePlugin(parseListener, jobHandler);
            plugin.preInit(processEngineConfiguration);

            verify(processEngineConfiguration).setCustomPostBPMNParseListeners(captor.capture());
            List<BpmnParseListener> result = captor.getValue();

            assertEquals(1, result.size());
            assertSame(parseListener, result.get(0));
        }
    }

    @Nested
    class JobHandlerRegistration {

        @Captor
        ArgumentCaptor<List<JobHandler>> captor;

        @Test
        void preInit_whenJobHandlerListIsNull_registersJobHandler() {
            when(processEngineConfiguration.getCustomJobHandlers()).thenReturn(null);

            new AgentOrchestratorEnginePlugin(parseListener, jobHandler).preInit(processEngineConfiguration);

            verify(processEngineConfiguration).setCustomJobHandlers(captor.capture());
            assertEquals(List.of(jobHandler), captor.getValue());
        }

        @Test
        void preInit_whenJobHandlerListIsEmpty_registersJobHandler() {
            when(processEngineConfiguration.getCustomJobHandlers()).thenReturn(new ArrayList<>());

            new AgentOrchestratorEnginePlugin(parseListener, jobHandler).preInit(processEngineConfiguration);

            verify(processEngineConfiguration).setCustomJobHandlers(captor.capture());
            assertEquals(List.of(jobHandler), captor.getValue());
        }

        @Test
        void preInit_withOtherJobHandlers_appendsJobHandler() {
            JobHandler<?> otherHandler = mock(JobHandler.class);
            when(otherHandler.getType()).thenReturn("other-type");
            when(processEngineConfiguration.getCustomJobHandlers()).thenReturn(new ArrayList<>(List.of(otherHandler)));

            new AgentOrchestratorEnginePlugin(parseListener, jobHandler).preInit(processEngineConfiguration);

            verify(processEngineConfiguration).setCustomJobHandlers(captor.capture());
            assertEquals(List.of(otherHandler, jobHandler), captor.getValue());
        }

        @Test
        void preInit_whenHandlerOfSameTypeAlreadyRegistered_doesNotAddDuplicate() {
            when(jobHandler.getType()).thenReturn(AgentOrchestrationJobHandler.TYPE);
            JobHandler<?> alreadyRegistered = mock(JobHandler.class);
            when(alreadyRegistered.getType()).thenReturn(AgentOrchestrationJobHandler.TYPE);
            when(processEngineConfiguration.getCustomJobHandlers())
                    .thenReturn(new ArrayList<>(List.of(alreadyRegistered)));

            new AgentOrchestratorEnginePlugin(parseListener, jobHandler).preInit(processEngineConfiguration);

            verify(processEngineConfiguration, never()).setCustomJobHandlers(any());
        }
    }
}
