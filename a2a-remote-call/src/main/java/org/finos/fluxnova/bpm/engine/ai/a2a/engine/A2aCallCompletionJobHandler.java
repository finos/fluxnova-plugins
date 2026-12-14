package org.finos.fluxnova.bpm.engine.ai.a2a.engine;

import org.finos.fluxnova.bpm.engine.impl.interceptor.CommandContext;
import org.finos.fluxnova.bpm.engine.impl.jobexecutor.JobHandler;
import org.finos.fluxnova.bpm.engine.impl.jobexecutor.JobHandlerConfiguration;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.JobEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Completes a waiting {@code a2a-remote} activity with the outcome of its remote call.
 *
 * <p>Created by {@link A2aRemoteCallExecutor} once the call has returned. Runs as a normal
 * engine job, so a failure while continuing the process after the activity (for example in
 * an output mapping or a following synchronous task) is retried and finally reported as an
 * incident, without calling the remote agent again.
 */
public class A2aCallCompletionJobHandler implements JobHandler<A2aCallCompletionJobHandler.Configuration> {

    private static final Logger LOG = LoggerFactory.getLogger(A2aCallCompletionJobHandler.class);

    public static final String TYPE = "a2a-remote-call-completion";

    @Override
    public String getType() {
        return TYPE;
    }

    @Override
    public void execute(Configuration configuration, ExecutionEntity execution,
                        CommandContext commandContext, String tenantId) {
        if (execution == null) {
            LOG.info("A2A - Completion job without execution; the activity is gone, nothing to do");
            return;
        }
        if (!configuration.activityInstanceId().equals(execution.getActivityInstanceId())) {
            LOG.info("A2A - Execution '{}' is no longer in the activity instance that made the call; "
                    + "discarding the outcome", execution.getId());
            execution.removeVariableLocal(A2aRemoteCallExecutor.OUTCOME_VARIABLE);
            return;
        }
        Object raw = execution.getVariableLocal(A2aRemoteCallExecutor.OUTCOME_VARIABLE);
        if (!(raw instanceof byte[] bytes)) {
            LOG.warn("A2A - No call outcome stored on execution '{}'; nothing to complete", execution.getId());
            return;
        }
        A2aCallOutcome outcome = A2aCallOutcome.fromBytes(bytes);
        execution.removeVariableLocal(A2aRemoteCallExecutor.OUTCOME_VARIABLE);
        execution.signal(A2aRemoteCallActivityBehaviour.CALL_COMPLETED_SIGNAL, outcome);
    }

    @Override
    public Configuration newConfiguration(String canonicalString) {
        return new Configuration(canonicalString);
    }

    @Override
    public void onDelete(Configuration configuration, JobEntity jobEntity) {
        // nothing to clean up: the outcome variable is removed with its execution
    }

    /** @param activityInstanceId the activity instance that made the call */
    public record Configuration(String activityInstanceId) implements JobHandlerConfiguration {
        @Override
        public String toCanonicalString() {
            return activityInstanceId;
        }
    }
}
