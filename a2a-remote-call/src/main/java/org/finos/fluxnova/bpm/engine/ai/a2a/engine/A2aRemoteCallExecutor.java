package org.finos.fluxnova.bpm.engine.ai.a2a.engine;

import org.finos.fluxnova.bpm.engine.OptimisticLockingException;
import org.finos.fluxnova.bpm.engine.ai.a2a.auth.A2aAuthenticationException;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aInvocationResult;
import org.finos.fluxnova.bpm.engine.ai.a2a.service.A2aInvocationService;
import org.finos.fluxnova.bpm.engine.impl.cfg.TransactionState;
import org.finos.fluxnova.bpm.engine.impl.context.Context;
import org.finos.fluxnova.bpm.engine.impl.interceptor.Command;
import org.finos.fluxnova.bpm.engine.impl.interceptor.CommandContext;
import org.finos.fluxnova.bpm.engine.impl.interceptor.CommandExecutor;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.finos.fluxnova.bpm.engine.impl.persistence.entity.MessageEntity;
import org.finos.fluxnova.bpm.engine.variable.Variables;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs remote A2A calls outside of any engine transaction.
 *
 * <p>The flow for one {@code a2a-remote} activity is:
 * <ol>
 *   <li>The activity behaviour resolves the request and calls {@link #callAfterCommit}; the
 *       activity then waits. Nothing is sent yet.</li>
 *   <li>Only when the engine transaction that started the activity <em>commits</em>, the
 *       request is handed to this executor's thread pool. If that transaction rolls back,
 *       the remote agent is never called.</li>
 *   <li>The HTTP call runs on a pool thread, holding no engine transaction or lock, so
 *       several remote calls of one process instance run in parallel.</li>
 *   <li>The outcome is recorded in a short, separate transaction: it is stored on the waiting
 *       execution and a completion job is created
 *       ({@link A2aCallCompletionJobHandler}).</li>
 *   <li>The completion job signals the activity, which stores the result or raises the error
 *       and leaves. If anything after the activity fails, only the completion job is retried
 *       (and ends in an incident after its retries), the remote agent is not called again.</li>
 * </ol>
 *
 * <p>A call that is in flight when the application stops is lost and the activity keeps
 * waiting; model a timer boundary event on the activity if that must be handled.
 */
public class A2aRemoteCallExecutor implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(A2aRemoteCallExecutor.class);

    /** Execution-local byte-array variable carrying the outcome to the completion job. */
    public static final String OUTCOME_VARIABLE = "_a2aCallOutcome";

    static final String ERROR_CODE = "a2a-remote-call-error";
    static final String AUTH_ERROR_CODE = "a2a-auth-error";

    private static final int MAX_RECORD_ATTEMPTS = 5;

    private final A2aInvocationService invocationService;
    private final ExecutorService pool;

    /**
     * @param invocationService  performs the HTTP call
     * @param maxConcurrentCalls the maximum number of remote calls running at the same time;
     *                           further calls are queued
     */
    public A2aRemoteCallExecutor(A2aInvocationService invocationService, int maxConcurrentCalls) {
        this(invocationService, Executors.newFixedThreadPool(Math.max(1, maxConcurrentCalls), threadFactory()));
    }

    /** For tests and custom thread management. The pool is shut down by {@link #close()}. */
    public A2aRemoteCallExecutor(A2aInvocationService invocationService, ExecutorService pool) {
        this.invocationService = invocationService;
        this.pool = pool;
    }

    /**
     * Schedules the call to run once the current engine transaction commits. Must be called
     * from within an engine command (for example from an activity behaviour).
     */
    public void callAfterCommit(A2aCallRequest request) {
        CommandExecutor commandExecutor =
                Context.getProcessEngineConfiguration().getCommandExecutorTxRequired();
        Context.getCommandContext().getTransactionContext().addTransactionListener(
                TransactionState.COMMITTED, committedContext -> submit(request, commandExecutor));
        LOG.debug("A2A - Call for activity '{}' (execution '{}') scheduled after commit",
                request.activityId(), request.executionId());
    }

    private void submit(A2aCallRequest request, CommandExecutor commandExecutor) {
        try {
            pool.execute(() -> run(request, commandExecutor));
        } catch (RejectedExecutionException e) {
            LOG.error("A2A - Call for activity '{}' (execution '{}') rejected because the executor is "
                    + "shut down; the activity keeps waiting", request.activityId(), request.executionId());
        }
    }

    void run(A2aCallRequest request, CommandExecutor commandExecutor) {
        A2aCallOutcome outcome = invoke(request);
        record(request, outcome, commandExecutor);
    }

    A2aCallOutcome invoke(A2aCallRequest request) {
        LOG.debug("A2A - Invoking remote agent at '{}' for activity '{}'", request.url(), request.activityId());
        try {
            // The activity instance id is the A2A messageId: it is unique per call, and the same
            // for every send of that call, so the remote agent can recognise a repeated message.
            A2aInvocationResult result = invocationService.invoke(
                    request.url(), request.prompt(), request.agentRef(), request.activityInstanceId());
            if (result.success()) {
                return A2aCallOutcome.success(result.responseText());
            }
            LOG.warn("A2A - Remote call failed for activity '{}': {}", request.activityId(), result.errorMessage());
            return A2aCallOutcome.failure(ERROR_CODE, result.errorMessage());
        } catch (A2aAuthenticationException e) {
            LOG.warn("A2A - Authentication failed for activity '{}': {}", request.activityId(), e.getMessage());
            return A2aCallOutcome.failure(AUTH_ERROR_CODE, e.getMessage());
        } catch (RuntimeException e) {
            LOG.warn("A2A - Unexpected error calling remote agent for activity '{}'", request.activityId(), e);
            return A2aCallOutcome.failure(ERROR_CODE,
                    "Unexpected error invoking A2A agent at " + request.url() + ": " + e.getMessage());
        }
    }

    /**
     * Records the outcome and creates the completion job. Retries only this short
     * transaction on optimistic locking conflicts; the remote call is never repeated.
     */
    private void record(A2aCallRequest request, A2aCallOutcome outcome, CommandExecutor commandExecutor) {
        for (int attempt = 1; attempt <= MAX_RECORD_ATTEMPTS; attempt++) {
            try {
                commandExecutor.execute(new RecordOutcomeCmd(request, outcome));
                return;
            } catch (OptimisticLockingException e) {
                LOG.debug("A2A - Conflict recording outcome for activity '{}' (attempt {}), retrying",
                        request.activityId(), attempt);
                sleepQuietly(50L * attempt);
            } catch (RuntimeException e) {
                LOG.error("A2A - Could not record the outcome of the call for activity '{}' (execution '{}'); "
                        + "the activity keeps waiting", request.activityId(), request.executionId(), e);
                return;
            }
        }
        LOG.error("A2A - Gave up recording the outcome for activity '{}' (execution '{}') after {} conflicts; "
                + "the activity keeps waiting", request.activityId(), request.executionId(), MAX_RECORD_ATTEMPTS);
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        pool.shutdown();
        try {
            if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {
                LOG.warn("A2A - Remote calls still running at shutdown; their activities keep waiting");
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private static ThreadFactory threadFactory() {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, "a2a-remote-call-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * Stores the outcome on the waiting execution and creates the completion job, unless the
     * activity instance that requested the call is no longer waiting.
     */
    static final class RecordOutcomeCmd implements Command<Void> {

        private final A2aCallRequest request;
        private final A2aCallOutcome outcome;

        RecordOutcomeCmd(A2aCallRequest request, A2aCallOutcome outcome) {
            this.request = request;
            this.outcome = outcome;
        }

        @Override
        public Void execute(CommandContext commandContext) {
            ExecutionEntity execution =
                    commandContext.getExecutionManager().findExecutionById(request.executionId());
            if (execution == null || !request.activityInstanceId().equals(execution.getActivityInstanceId())) {
                LOG.info("A2A - Activity '{}' (execution '{}') is no longer waiting for this call; "
                        + "discarding its outcome", request.activityId(), request.executionId());
                return null;
            }
            execution.setVariableLocal(OUTCOME_VARIABLE, Variables.byteArrayValue(outcome.toBytes()));

            MessageEntity job = new MessageEntity();
            job.setExecution(execution);
            job.setJobHandlerType(A2aCallCompletionJobHandler.TYPE);
            job.setJobHandlerConfigurationRaw(request.activityInstanceId());
            commandContext.getJobManager().insertAndHintJobExecutor(job);
            return null;
        }
    }
}
