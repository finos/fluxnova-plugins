package org.finos.fluxnova.bpm.engine.ai.a2a.engine;

/**
 * A remote A2A call requested by a waiting {@code a2a-remote} activity, with all
 * expressions already resolved against the execution.
 *
 * @param executionId        the execution waiting in the activity
 * @param activityInstanceId the activity instance that requested the call; a completion for
 *                           another activity instance (for example after the activity was
 *                           cancelled and re-entered) is discarded
 * @param activityId         the BPMN element id of the activity, for logging
 * @param url                the resolved agent URL
 * @param prompt             the resolved prompt
 * @param agentRef           the resolved auth reference; may be {@code null}
 */
public record A2aCallRequest(
    String executionId,
    String activityInstanceId,
    String activityId,
    String url,
    String prompt,
    String agentRef
) {
}
