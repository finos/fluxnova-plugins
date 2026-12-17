package org.finos.fluxnova.bpm.engine.ai.agent.discovery.extract;

import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolEntry;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;

import java.util.Optional;

/**
 * Extension point for describing a tool activity to the LLM.
 *
 * <p>The {@link AdHocSubProcessCatalogueBuilder} builds a default {@link AgentToolEntry}
 * for every startable activity in an agentic scope, from the activity's name,
 * documentation and input/output mappings. Each registered contributor is then asked, in
 * order, whether it handles the activity; the first one that returns an entry wins.
 * Contributors let a plugin that provides a custom activity type (for example a remote agent
 * call) supply its own name, description or input schema, without the agentic subprocess
 * knowing about that activity type.
 *
 * <p>The activity is still started and run by the engine like any other tool: a
 * contributor only changes how the tool is described.
 *
 * <p>The catalogue is built inside the orchestration transaction and cached per process
 * definition, so implementations must be fast, side-effect free and must not perform
 * blocking I/O such as network calls. Values that can only be resolved against a running
 * execution belong in an {@link org.finos.fluxnova.bpm.engine.ai.agent.discovery.runtime.AgentToolCatalogueEnricher}.
 */
@FunctionalInterface
public interface AgentToolEntryContributor {

    /**
     * @param activity     the startable tool activity
     * @param defaultEntry the entry the builder would use; contributors usually derive their
     *                     entry from it so {@code reads} and {@code writes} are kept
     * @return the entry to use for the activity, or empty if this contributor does not
     *         handle it
     */
    Optional<AgentToolEntry> contribute(ActivityImpl activity, AgentToolEntry defaultEntry);
}
