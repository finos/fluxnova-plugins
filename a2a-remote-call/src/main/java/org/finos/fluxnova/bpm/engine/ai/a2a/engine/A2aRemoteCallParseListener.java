package org.finos.fluxnova.bpm.engine.ai.a2a.engine;

import org.finos.fluxnova.bpm.engine.ActivityTypes;
import org.finos.fluxnova.bpm.engine.BpmnParseException;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardPrefetcher;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardUrls;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aRemoteCallConfig;
import org.finos.fluxnova.bpm.engine.impl.bpmn.helper.BpmnProperties;
import org.finos.fluxnova.bpm.engine.impl.bpmn.parser.AbstractBpmnParseListener;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ScopeImpl;
import org.finos.fluxnova.bpm.engine.impl.util.xml.Element;
import org.finos.fluxnova.bpm.engine.impl.util.xml.Namespace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * BPMN parse listener that processes {@code <a2a-remote:config>} on service tasks
 * with {@code camunda:type="a2a-remote"}.
 * <p>
 * A service task is handled when it has {@code camunda:type="a2a-remote"}. Such a task
 * must carry an {@code <a2a-remote:config>} extension element with a non-blank {@code url},
 * and a non-blank {@code prompt} unless it is a direct child of an ad-hoc subprocess (agent
 * tool, where the LLM supplies the message); otherwise deployment fails with a
 * {@link BpmnParseException}.
 * <p>
 * The task gets the {@link A2aRemoteCallActivityBehaviour}: it is a wait state whose remote
 * call runs after the starting transaction commits (see {@link A2aRemoteCallExecutor}), so
 * no {@code asyncBefore} is needed. Modelers may still set {@code asyncBefore} for their own
 * reasons, for example to return from {@code startProcessInstance} before the expressions
 * are evaluated.
 * <p>
 * No network requests are issued during parsing. For agent tools with a literal URL, the
 * agent card is requested from the {@link AgentCardPrefetcher}, which fetches it in the
 * background.
 */
public class A2aRemoteCallParseListener extends AbstractBpmnParseListener {

    private static final Logger LOG = LoggerFactory.getLogger(A2aRemoteCallParseListener.class);

    private static final Namespace A2A_REMOTE_NS =
            new Namespace("http://fluxnova.finos.org/schema/1.0/ai/a2a-remote");

    private static final Namespace FLUXNOVA_NS =
            new Namespace("http://camunda.org/schema/1.0/bpmn");

    public static final String A2A_REMOTE_TYPE = "a2a-remote";

    /** Activity property holding the parsed {@link A2aRemoteCallConfig}. */
    public static final String CONFIG_PROPERTY_KEY = "a2aRemoteCallConfig";

    private final A2aRemoteCallExecutor callExecutor;
    private final AgentCardPrefetcher cardPrefetcher;

    /**
     * Creates a parse listener without a call executor.
     * In this mode, the listener stores config but does not set the activity behaviour.
     * Useful for testing and when behaviour is set externally.
     */
    public A2aRemoteCallParseListener() {
        this(null, AgentCardPrefetcher.NONE);
    }

    /**
     * @param callExecutor   runs the remote calls; when {@code null}, only the config is
     *                       stored and no behaviour is set
     * @param cardPrefetcher asked to fetch the agent card of agent tools with a literal URL
     */
    public A2aRemoteCallParseListener(A2aRemoteCallExecutor callExecutor, AgentCardPrefetcher cardPrefetcher) {
        this.callExecutor = callExecutor;
        this.cardPrefetcher = cardPrefetcher != null ? cardPrefetcher : AgentCardPrefetcher.NONE;
    }

    @Override
    public void parseServiceTask(Element element, ScopeImpl scope, ActivityImpl activity) {
        String type = element.attributeNS(FLUXNOVA_NS, "type");
        if (!A2A_REMOTE_TYPE.equals(type)) {
            return;
        }

        String elementId = element.attribute("id");

        // camunda:type="a2a-remote" declares intent: a missing config is a modeling error.
        // Fail at deployment rather than per process instance at runtime. As a claimed custom
        // service task type, the engine leaves validation and the behaviour to this listener.
        Element extensionElements = element.element("extensionElements");
        if (extensionElements == null) {
            throw new BpmnParseException(
                    "Element '" + elementId + "': service task with type '" + A2A_REMOTE_TYPE
                            + "' requires <extensionElements> containing <a2a-remote:config>",
                    element);
        }

        Element configElement = extensionElements.elementNS(A2A_REMOTE_NS, "config");
        if (configElement == null) {
            throw new BpmnParseException(
                    "Element '" + elementId + "': service task with type '" + A2A_REMOTE_TYPE
                            + "' requires an <a2a-remote:config> extension element",
                    element);
        }
        String url = configElement.attribute("url");
        String prompt = configElement.attribute("prompt");
        String name = configElement.attribute("name");
        String description = configElement.attribute("description");
        String agentRef = configElement.attribute("agent-ref");
        String timeoutStr = configElement.attribute("timeout");
        String resultVariable = configElement.attribute("resultVariable", null);

        if (url == null || url.isBlank()) {
            throw new BpmnParseException(
                    "Element '" + elementId + "': <a2a-remote:config> requires a non-blank 'url' attribute",
                    element);
        }

        boolean agentTool = isInAdHocSubProcess(scope);

        // prompt is optional only for agent tools (direct children of an ad-hoc subprocess),
        // where the LLM supplies the message. A standalone task without a prompt can never run.
        if ((prompt == null || prompt.isBlank()) && !agentTool) {
            throw new BpmnParseException(
                    "Element '" + elementId + "': <a2a-remote:config> requires a non-blank 'prompt' "
                            + "attribute outside an ad-hoc subprocess",
                    element);
        }

        if (description == null || description.isBlank()) {
            LOG.warn("A2A - Element '{}': <a2a-remote:config> has blank 'description' — "
                    + "LLM tool selection may be impaired", elementId);
        }

        if (agentRef == null || agentRef.isBlank()) {
            LOG.warn("A2A - Element '{}': <a2a-remote:config> is missing 'agent-ref' attribute — "
                    + "authentication and agent routing may not work correctly", elementId);
        }

        Long timeout = null;
        if (timeoutStr != null && !timeoutStr.isBlank()) {
            try {
                timeout = Long.parseLong(timeoutStr);
            } catch (NumberFormatException e) {
                LOG.warn("A2A - Element '{}': invalid 'timeout' value '{}' — ignoring", elementId, timeoutStr);
            }
        }

        A2aRemoteCallConfig config = new A2aRemoteCallConfig(
                url,
                prompt == null || prompt.isBlank() ? null : prompt,
                name == null || name.isBlank() ? "" : name,
                description == null || description.isBlank() ? "" : description,
                agentRef == null || agentRef.isBlank() ? null : agentRef,
                timeout,
                resultVariable == null || resultVariable.isBlank() ? null : resultVariable.trim()
        );

        activity.setProperty(CONFIG_PROPERTY_KEY, config);

        if (callExecutor != null) {
            activity.setActivityBehavior(new A2aRemoteCallActivityBehaviour(callExecutor));
        }

        if (agentTool && !AgentCardUrls.isExpression(config.url())
                && !AgentCardUrls.isExpression(config.agentRef())) {
            // Agent card name/description/skills describe the tool to the LLM. Fetch it in the
            // background so the first orchestration turn can already use it. EL URLs are only
            // known per instance and are fetched on the first turn that resolves them.
            cardPrefetcher.prefetch(config.url(), config.agentRef());
        }

        LOG.debug("A2A - Parsed remote call config on service task '{}': url={}, agentTool={}",
                elementId, url, agentTool);
    }

    /**
     * Whether the task's direct parent scope is an ad-hoc subprocess, i.e. the task can be an
     * agent tool. The parser sets the parent's {@code type} property before parsing its children.
     */
    private static boolean isInAdHocSubProcess(ScopeImpl scope) {
        return scope instanceof ActivityImpl parent
                && ActivityTypes.SUB_PROCESS_AD_HOC.equals(parent.getProperty(BpmnProperties.TYPE.getName()));
    }
}
