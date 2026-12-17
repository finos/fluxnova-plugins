package org.finos.fluxnova.bpm.engine.ai.a2a.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.Map;

/**
 * Default implementation of {@link A2aAuthProvider} that resolves authentication
 * headers from {@link A2aAuthProperties}.
 *
 * <p>Fails closed: an {@code agent-ref} without an auth configuration is rejected with an
 * {@link A2aAuthenticationException} instead of being called without authentication. To call
 * an agent without authentication, either leave {@code agent-ref} out or configure
 * {@code fluxnova.a2a.agents.<agent-ref>.auth.type: none}.
 *
 * <p>Registered as a Spring bean with {@code @ConditionalOnMissingBean}, allowing
 * applications to override with custom logic (e.g., OAuth2 token refresh, vault lookup).
 */
public class A2aAuthProviderImpl implements A2aAuthProvider {

    private static final Logger LOG = LoggerFactory.getLogger(A2aAuthProviderImpl.class);

    private final A2aAuthProperties properties;

    public A2aAuthProviderImpl(A2aAuthProperties properties) {
        this.properties = properties;
    }

    @Override
    public Map<String, String> getAuthHeaders(String agentRef) {
        if (agentRef == null || agentRef.isBlank()) {
            return Collections.emptyMap();
        }

        Map<String, A2aAuthProperties.AgentEntry> agents = properties.getAgents();
        A2aAuthProperties.AgentEntry agentEntry = agents == null ? null : agents.get(agentRef);
        if (agentEntry == null || agentEntry.getAuth() == null) {
            LOG.warn("No auth config found for agent-ref '{}'; refusing to call the agent without authentication",
                    agentRef);
            throw new A2aAuthenticationException("No authentication is configured for agent-ref '" + agentRef
                    + "'. Configure fluxnova.a2a.agents." + agentRef + ".auth.*, or set its auth.type to 'none' "
                    + "to call the agent without authentication.");
        }

        return agentEntry.getAuth().resolveHeaders();
    }
}
