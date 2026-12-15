package org.finos.fluxnova.bpm.engine.ai.a2a.auth;

import java.util.Map;

/**
 * Resolves authentication headers for a given agent reference.
 *
 * <p>Implementations look up the agent-ref in the configured properties and return
 * the appropriate HTTP headers (e.g., {@code Authorization: Bearer <token>} or a
 * custom API key header).
 *
 * <p>The default implementation returns an empty map when agentRef is null or blank, or
 * when the configured auth type is {@code none}, and throws an
 * {@link A2aAuthenticationException} when agentRef has no matching configuration (fail
 * closed). An exception thrown by a provider stops the call: for an invocation it surfaces
 * as {@code a2a-auth-error}, for an agent card fetch the card is not fetched.
 *
 * <p>Registered as a Spring bean with {@code @ConditionalOnMissingBean} to allow
 * applications to override with custom authentication logic (e.g., OAuth2 token refresh).
 */
public interface A2aAuthProvider {

    /**
     * Returns authentication headers for the given agent reference.
     *
     * @param agentRef the agent reference from BPMN config, may be null or blank
     * @return map of header-name → header-value; empty if no authentication is to be applied
     * @throws A2aAuthenticationException if the agent must not be called (for example, no
     *         auth configuration for a given agentRef)
     */
    Map<String, String> getAuthHeaders(String agentRef);
}
