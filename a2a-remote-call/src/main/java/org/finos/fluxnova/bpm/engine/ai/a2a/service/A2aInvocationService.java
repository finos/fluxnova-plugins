package org.finos.fluxnova.bpm.engine.ai.a2a.service;

import org.finos.fluxnova.bpm.engine.ai.a2a.auth.A2aAuthProvider;
import org.finos.fluxnova.bpm.engine.ai.a2a.auth.A2aAuthenticationException;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aInvocationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Sends synchronous A2A v0.3.0 {@code message/send} JSON-RPC requests using Spring RestClient.
 *
 * <p>Supported subset of the protocol:
 * <ul>
 *   <li>Request: one user {@link #buildJsonRpcRequest text message} with a {@code messageId},
 *       sent with {@code configuration.blocking = true} so the agent answers once the task
 *       has reached a final state.</li>
 *   <li>Response: a direct {@code Message} result, or a {@code Task} result in any of the
 *       v0.3.0 task states. {@code completed} is a success; every other state is reported as
 *       a failure with the agent's status message ({@code auth-required} as an
 *       {@link A2aAuthenticationException}).</li>
 * </ul>
 * Streaming ({@code message/stream}), polling with {@code tasks/get}, push notifications and
 * multi-turn conversations ({@code input-required}) are not supported.
 */
public class A2aInvocationService {

    private static final Logger LOG = LoggerFactory.getLogger(A2aInvocationService.class);
    private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder().build();

    private final RestClient restClient;
    private final A2aAuthProvider authProvider;

    public A2aInvocationService(RestClient restClient, A2aAuthProvider authProvider) {
        this.restClient = restClient;
        this.authProvider = authProvider;
    }

    /** Backward-compatible constructor (no auth provider — no auth applied). */
    public A2aInvocationService(RestClient restClient) {
        this(restClient, agentRef -> Map.of());
    }

    /**
     * Invokes a remote A2A agent with a prompt instruction (no auth).
     *
     * @param url    the remote agent's base URL (HTTP POST target)
     * @param prompt the instruction text to send
     * @return A2aInvocationResult — success with responseText, or failure with errorMessage
     */
    public A2aInvocationResult invoke(String url, String prompt) {
        return invoke(url, prompt, null);
    }

    /**
     * Invokes a remote A2A agent with a prompt instruction and authentication.
     *
     * @param url      the remote agent's base URL (HTTP POST target)
     * @param prompt   the instruction text to send
     * @param agentRef the agent reference for auth lookup (may be null)
     * @return A2aInvocationResult — success with responseText, or failure with errorMessage
     * @throws A2aAuthenticationException if the remote agent returns HTTP 401 or 403
     */
    public A2aInvocationResult invoke(String url, String prompt, String agentRef) {
        return invoke(url, prompt, agentRef, null);
    }

    /**
     * Invokes a remote A2A agent with a prompt instruction, authentication and a caller-chosen
     * message id.
     *
     * @param url       the remote agent's base URL (HTTP POST target)
     * @param prompt    the instruction text to send
     * @param agentRef  the agent reference for auth lookup (may be null)
     * @param messageId the A2A {@code messageId} of the sent message; a stable value lets the
     *                  remote agent recognise a repeated message. {@code null} or blank
     *                  generates a random UUID
     * @return A2aInvocationResult — success with responseText, or failure with errorMessage
     * @throws A2aAuthenticationException if no authentication is configured for a given
     *         {@code agentRef}, if the remote agent returns HTTP 401 or 403, or if it reports
     *         the task state {@code auth-required}
     */
    public A2aInvocationResult invoke(String url, String prompt, String agentRef, String messageId) {
        String requestId = UUID.randomUUID().toString();
        String effectiveMessageId = messageId == null || messageId.isBlank()
                ? UUID.randomUUID().toString() : messageId;
        String requestBody = buildJsonRpcRequest(requestId, effectiveMessageId, prompt);

        // A2A v0.3.0: if the URL has no path (just host:port), the agent should accept
        // POST at the root. But some agents use a dedicated path. We POST to the URL as-is.
        String responseBody;
        try {
            Map<String, String> authHeaders = authProvider.getAuthHeaders(agentRef);
            var requestSpec = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON);

            for (Map.Entry<String, String> header : authHeaders.entrySet()) {
                requestSpec = requestSpec.header(header.getKey(), header.getValue());
            }

            responseBody = requestSpec
                    .body(requestBody)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException e) {
            // Detect 401/403 for auth-specific error handling
            if (isAuthError(e)) {
                int statusCode = extractStatusCode(e);
                String body = extractResponseBody(e);
                throw new A2aAuthenticationException(statusCode, body);
            }
            LOG.error("A2A invocation failed for URL '{}': {}", url, e.getMessage(), e);
            return A2aInvocationResult.failure("HTTP error invoking A2A agent at " + url + ": " + e.getMessage());
        } catch (A2aAuthenticationException e) {
            // e.g. no auth configured for the agent-ref: fail closed, never call unauthenticated
            throw e;
        } catch (Exception e) {
            LOG.error("Unexpected error during A2A invocation for URL '{}': {}", url, e.getMessage(), e);
            return A2aInvocationResult.failure("Unexpected error invoking A2A agent at " + url + ": " + e.getMessage());
        }

        return parseResponse(url, responseBody);
    }

    /**
     * Builds the {@code message/send} request: a single user {@code Message} (with the required
     * {@code messageId} and {@code kind}) carrying the prompt as one text part, and
     * {@code configuration.blocking = true}.
     */
    private String buildJsonRpcRequest(String requestId, String messageId, String prompt) {
        try {
            var root = OBJECT_MAPPER.createObjectNode();
            root.put("jsonrpc", "2.0");
            root.put("id", requestId);
            root.put("method", "message/send");

            var params = root.putObject("params");
            var message = params.putObject("message");
            message.put("role", "user");
            var parts = message.putArray("parts");
            var part = parts.addObject();
            part.put("kind", "text");
            part.put("text", prompt);
            message.put("messageId", messageId);
            message.put("kind", "message");

            // Ask the agent to answer only once the task is in a final (or interrupted) state;
            // this client does not poll with tasks/get.
            params.putObject("configuration").put("blocking", true);

            return OBJECT_MAPPER.writeValueAsString(root);
        } catch (Exception e) {
            // This should never happen with programmatic construction
            throw new IllegalStateException("Failed to construct JSON-RPC request", e);
        }
    }

    private A2aInvocationResult parseResponse(String url, String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            LOG.error("A2A agent at '{}' returned empty response body", url);
            return A2aInvocationResult.failure("A2A agent at " + url + " returned empty response body");
        }

        JsonNode root;
        try {
            root = OBJECT_MAPPER.readTree(responseBody);
        } catch (Exception e) {
            LOG.error("Failed to parse JSON response from A2A agent at '{}': {}", url, e.getMessage(), e);
            return A2aInvocationResult.failure("Malformed JSON response from A2A agent at " + url + ": " + e.getMessage());
        }

        // Check for JSON-RPC error
        JsonNode errorNode = root.get("error");
        if (errorNode != null && !errorNode.isNull()) {
            String errorMessage = extractJsonRpcError(errorNode);
            LOG.error("A2A agent at '{}' returned JSON-RPC error: {}", url, errorMessage);
            return A2aInvocationResult.failure("JSON-RPC error from A2A agent at " + url + ": " + errorMessage);
        }

        // Extract result
        JsonNode resultNode = root.get("result");
        if (resultNode == null || resultNode.isNull()) {
            LOG.error("A2A agent at '{}' returned response with no 'result' field", url);
            return A2aInvocationResult.failure("Malformed response from A2A agent at " + url + ": missing 'result' field");
        }

        if (!resultNode.isObject()) {
            LOG.error("A2A agent at '{}' returned a 'result' that is not an object", url);
            return A2aInvocationResult.failure("Malformed response from A2A agent at " + url + ": 'result' is not an object");
        }

        // A2A v0.3.0: message/send returns either a Message or a Task
        if (isMessageResult(resultNode)) {
            return A2aInvocationResult.success(textOfParts(resultNode.get("parts")));
        }

        // Task: check status.state
        JsonNode statusNode = resultNode.get("status");
        if (statusNode == null || statusNode.isNull()) {
            LOG.error("A2A agent at '{}' returned response with no 'result.status' field", url);
            return A2aInvocationResult.failure("Malformed response from A2A agent at " + url + ": missing 'result.status' field");
        }

        JsonNode stateNode = statusNode.get("state");
        if (stateNode == null || stateNode.isNull() || !stateNode.isString()) {
            LOG.error("A2A agent at '{}' returned response with no 'result.status.state' field", url);
            return A2aInvocationResult.failure("Malformed response from A2A agent at " + url + ": missing 'result.status.state' field");
        }

        String state = stateNode.asString();
        String statusText = statusMessageText(statusNode);
        String taskId = scalarText(resultNode.get("id"));

        return switch (state) {
            case "completed" -> extractCompletedResult(resultNode, statusText);
            case "failed" -> failure(url, state, statusText != null ? statusText
                    : "Remote agent task failed (no details provided)");
            case "rejected" -> failure(url, state, "Remote agent rejected the task"
                    + detail(statusText));
            case "canceled" -> failure(url, state, "Remote agent task was canceled"
                    + detail(statusText));
            case "input-required" -> failure(url, state, "Remote agent requires more input, but multi-turn "
                    + "conversations are not supported" + detail(statusText));
            case "auth-required" -> {
                LOG.error("A2A agent at '{}' reported task state auth-required", url);
                throw new A2aAuthenticationException("Remote agent at " + url + " requires authentication "
                        + "(task state auth-required)" + detail(statusText));
            }
            case "submitted", "working" -> failure(url, state, "Remote agent task is still running (state '"
                    + state + "'" + (taskId != null ? ", task id " + taskId : "")
                    + "); asynchronous tasks are not supported" + detail(statusText));
            case "unknown" -> failure(url, state, "Remote agent task is in state 'unknown'"
                    + detail(statusText));
            default -> {
                LOG.error("A2A agent at '{}' returned unsupported task state: {}", url, state);
                yield A2aInvocationResult.failure("Unsupported task state: " + state);
            }
        };
    }

    /**
     * A result is a {@code Message} if it says so ({@code kind: "message"}), or, for agents that
     * omit the discriminator, if it has {@code parts} but no task {@code status}.
     */
    private static boolean isMessageResult(JsonNode resultNode) {
        String kind = scalarText(resultNode.get("kind"));
        if (kind != null) {
            return "message".equals(kind);
        }
        JsonNode parts = resultNode.get("parts");
        return parts != null && parts.isArray() && resultNode.get("status") == null;
    }

    /**
     * Text of all artifacts of a completed task. Agents that answer in the status message
     * instead of an artifact are supported: without artifact text, the status message text
     * is used.
     */
    private static A2aInvocationResult extractCompletedResult(JsonNode resultNode, String statusText) {
        List<String> textParts = new ArrayList<>();
        JsonNode artifactsNode = resultNode.get("artifacts");
        if (artifactsNode != null && artifactsNode.isArray()) {
            for (JsonNode artifact : artifactsNode) {
                String text = textOfParts(artifact.get("parts"));
                if (!text.isEmpty()) {
                    textParts.add(text);
                }
            }
        }
        if (textParts.isEmpty() && statusText != null) {
            return A2aInvocationResult.success(statusText);
        }
        return A2aInvocationResult.success(String.join("\n", textParts));
    }

    private static A2aInvocationResult failure(String url, String state, String message) {
        LOG.error("A2A agent at '{}' ended in task state '{}': {}", url, state, message);
        return A2aInvocationResult.failure(message);
    }

    /** {@code ": <text>"}, or an empty string without text. */
    private static String detail(String text) {
        return text == null ? "" : ": " + text;
    }

    /**
     * Text of {@code status.message}. In A2A v0.3.0 this is a {@code Message} object, whose text
     * parts are joined; a plain string (sent by some agents) is accepted as well. Returns
     * {@code null} if there is no non-blank text.
     */
    private static String statusMessageText(JsonNode statusNode) {
        JsonNode messageNode = statusNode.get("message");
        if (messageNode == null || messageNode.isNull()) {
            return null;
        }
        String text = messageNode.isString() ? messageNode.asString()
                : messageNode.isObject() ? textOfParts(messageNode.get("parts")) : "";
        return text.isBlank() ? null : text;
    }

    /**
     * Joins the {@code text} parts of a parts array with a newline. Parts of other kinds
     * (file, data) and non-scalar values are skipped. Returns an empty string if there is no
     * text.
     */
    private static String textOfParts(JsonNode partsNode) {
        if (partsNode == null || !partsNode.isArray()) {
            return "";
        }
        List<String> texts = new ArrayList<>();
        for (JsonNode part : partsNode) {
            JsonNode textNode = part.get("text");
            // Jackson 3: asString() throws on object/array nodes, so read scalars only
            if ("text".equals(scalarText(part.get("kind")))
                    && textNode != null && textNode.isValueNode() && !textNode.isNull()) {
                texts.add(textNode.asString());
            }
        }
        return String.join("\n", texts);
    }

    /** Text of a string node, or {@code null} for a missing or non-string node. */
    private static String scalarText(JsonNode node) {
        return node != null && node.isString() ? node.asString() : null;
    }

    private String extractJsonRpcError(JsonNode errorNode) {
        StringBuilder sb = new StringBuilder();
        JsonNode codeNode = errorNode.get("code");
        if (codeNode != null) {
            sb.append("code=").append(scalarOrJson(codeNode));
        }
        JsonNode messageNode = errorNode.get("message");
        if (messageNode != null) {
            if (!sb.isEmpty()) {
                sb.append(", ");
            }
            sb.append("message=").append(scalarOrJson(messageNode));
        }
        if (sb.isEmpty()) {
            return errorNode.toString();
        }
        return sb.toString();
    }

    /**
     * Text of a scalar node, or the JSON of a container node. Jackson 3's {@code asString()}
     * throws on object/array nodes, and remote agents may send either.
     */
    private static String scalarOrJson(JsonNode node) {
        return node.isValueNode() ? node.asString() : node.toString();
    }

    private boolean isAuthError(RestClientException e) {
        if (e instanceof org.springframework.web.client.HttpClientErrorException httpErr) {
            int code = httpErr.getStatusCode().value();
            return code == 401 || code == 403;
        }
        return false;
    }

    private int extractStatusCode(RestClientException e) {
        if (e instanceof org.springframework.web.client.HttpClientErrorException httpErr) {
            return httpErr.getStatusCode().value();
        }
        return 0;
    }

    private String extractResponseBody(RestClientException e) {
        if (e instanceof org.springframework.web.client.HttpClientErrorException httpErr) {
            return httpErr.getResponseBodyAsString();
        }
        return null;
    }
}
