package org.finos.fluxnova.bpm.engine.ai.a2a.engine;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;

/**
 * Outcome of one remote A2A call, handed from the call thread back to the waiting activity.
 *
 * @param success      whether the remote agent completed the task
 * @param responseText the agent's response text on success; {@code null} otherwise
 * @param errorCode    BPMN error code on failure ({@code a2a-remote-call-error} or
 *                     {@code a2a-auth-error}); {@code null} on success
 * @param errorMessage description of the failure; {@code null} on success
 */
public record A2aCallOutcome(boolean success, String responseText, String errorCode, String errorMessage) {

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    public static A2aCallOutcome success(String responseText) {
        return new A2aCallOutcome(true, responseText, null, null);
    }

    public static A2aCallOutcome failure(String errorCode, String errorMessage) {
        return new A2aCallOutcome(false, null, errorCode, errorMessage);
    }

    /** Serialises the outcome for storage in a byte-array variable (no string length limit). */
    byte[] toBytes() {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("success", success);
        node.put("responseText", responseText);
        node.put("errorCode", errorCode);
        node.put("errorMessage", errorMessage);
        return MAPPER.writeValueAsString(node).getBytes(StandardCharsets.UTF_8);
    }

    static A2aCallOutcome fromBytes(byte[] bytes) {
        JsonNode node = MAPPER.readTree(new String(bytes, StandardCharsets.UTF_8));
        return new A2aCallOutcome(
                node.path("success").asBoolean(false),
                text(node, "responseText"),
                text(node, "errorCode"),
                text(node, "errorMessage"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }
}
