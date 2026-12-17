package org.finos.fluxnova.bpm.engine.ai.a2a.discovery;

import java.util.List;

/** URL helpers for locating a remote agent's card. */
public final class AgentCardUrls {

    /**
     * Trailing path segments that identify an A2A JSON-RPC task endpoint rather than the
     * agent base URL. The agent card lives under the base URL.
     */
    private static final List<String> TASK_ENDPOINT_SUFFIXES = List.of("/tasks/sendSubscribe", "/tasks/send");

    private AgentCardUrls() {
    }

    /** @return whether the value contains an EL expression that must be resolved at runtime */
    public static boolean isExpression(String value) {
        return value != null && (value.contains("${") || value.contains("#{"));
    }

    /**
     * Derives the base URL under which the agent card is published
     * ({@code <base>/.well-known/agent-card.json}) from the configured invocation URL.
     * Strips a trailing slash and a trailing A2A task endpoint segment such as
     * {@code /tasks/send}; other URLs are returned unchanged.
     *
     * @param invocationUrl the resolved (non-EL) agent URL from the BPMN config
     * @return the agent card base URL, or {@code null} if the input is null or blank
     */
    public static String cardBaseUrl(String invocationUrl) {
        if (invocationUrl == null || invocationUrl.isBlank()) {
            return null;
        }
        String url = stripTrailingSlash(invocationUrl.trim());
        for (String suffix : TASK_ENDPOINT_SUFFIXES) {
            if (url.endsWith(suffix)) {
                return stripTrailingSlash(url.substring(0, url.length() - suffix.length()));
            }
        }
        return url;
    }

    private static String stripTrailingSlash(String url) {
        String result = url;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
