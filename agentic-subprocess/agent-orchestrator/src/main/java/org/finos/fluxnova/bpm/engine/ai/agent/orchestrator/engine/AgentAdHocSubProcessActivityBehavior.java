package org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.engine;

import org.finos.fluxnova.bpm.engine.delegate.DelegateExecution;
import org.finos.fluxnova.bpm.engine.impl.bpmn.behavior.AdHocSubProcessActivityBehavior;
import org.finos.fluxnova.bpm.engine.impl.pvm.delegate.ActivityExecution;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;

/**
 * Custom {@link AdHocSubProcessActivityBehavior} for agentic ad-hoc subprocesses.
 *
 * <p>Disables ad-hoc auto-completion so the subprocess remains active between LLM turns, and emits
 * tool completion when a triggered child execution finishes its activity fragment instead of when
 * the starter activity alone ends.
 */
public class AgentAdHocSubProcessActivityBehavior extends AdHocSubProcessActivityBehavior {

    private final SubprocessToolCompletionListener subprocessToolCompletionListener;

    public AgentAdHocSubProcessActivityBehavior(
            SubprocessToolCompletionListener subprocessToolCompletionListener) {
        this.subprocessToolCompletionListener = subprocessToolCompletionListener;
    }

    @Override
    protected boolean isAutoCompleteEnabled(ActivityImpl activity) {
        return false;
    }

    @Override
    public void concurrentChildExecutionEnded(
            ActivityExecution scopeExecution, ActivityExecution endedExecution) {
        if (endedExecution instanceof DelegateExecution delegateExecution) {
            subprocessToolCompletionListener.notify(delegateExecution);
        }
        super.concurrentChildExecutionEnded(scopeExecution, endedExecution);
    }
}
