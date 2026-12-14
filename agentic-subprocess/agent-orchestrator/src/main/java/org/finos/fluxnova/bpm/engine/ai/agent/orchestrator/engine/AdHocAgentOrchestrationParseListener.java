package org.finos.fluxnova.bpm.engine.ai.agent.orchestrator.engine;

import org.finos.fluxnova.bpm.engine.ActivityTypes;
import org.finos.fluxnova.bpm.engine.BpmnParseException;
import org.finos.fluxnova.bpm.engine.impl.bpmn.behavior.AdHocSubProcessValidationHelper;
import org.finos.fluxnova.bpm.engine.impl.bpmn.parser.AbstractBpmnParseListener;
import org.finos.fluxnova.bpm.engine.impl.bpmn.parser.BpmnParse;
import org.finos.fluxnova.bpm.engine.impl.pvm.PvmActivity;
import org.finos.fluxnova.bpm.engine.impl.pvm.PvmEvent;
import org.finos.fluxnova.bpm.engine.impl.pvm.PvmTransition;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityStartBehavior;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ScopeImpl;
import org.finos.fluxnova.bpm.engine.impl.util.xml.Element;
import org.finos.fluxnova.bpm.engine.shared.agent.AgentModelConstants;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/*
 * For AdHoc Subprocesses, the engine treats it as a more general subprocess at parsetime, so we
 * override parseSubProcess instead of the presumed parseAdHocSubProcess. This is different to
 * termination of the process, where a specific "completeAdHocSubProcess" method was implemented.
 */
public class AdHocAgentOrchestrationParseListener extends AbstractBpmnParseListener {

    private static final String EMBEDDED_SUBPROCESS_GUIDANCE =
            " Wrap the tool in an embedded subprocess (<subProcess>) instead.";

    private final AgentSubprocessEntryListener subprocessEntryListener;
    private final SubprocessToolCompletionListener subprocessToolCompletionListener;

    public AdHocAgentOrchestrationParseListener(
            AgentSubprocessEntryListener subprocessEntryListener,
            SubprocessToolCompletionListener subprocessToolCompletionListener) {
        this.subprocessEntryListener = subprocessEntryListener;
        this.subprocessToolCompletionListener = subprocessToolCompletionListener;
    }

    @Override
    public void parseSubProcess(Element element, ScopeImpl scope, ActivityImpl activity) {
        if (!ActivityTypes.SUB_PROCESS_AD_HOC.equals(element.getTagName())) {
            return;
        }
        Element ext = element.element("extensionElements");
        if (ext == null) {
            return;
        }
        if (ext.elementNS(AgentModelConstants.AGENT_NS, "config") == null) {
            return;
        }

        if (isExplicitAutoCompleteTrue(element)) {
            throw new BpmnParseException(
                    "Agent ad-hoc subprocess '" + element.attribute("id")
                            + "' cannot enable autoComplete (remove autoComplete=\"true\" or set autoComplete=\"false\")",
                    element);
        }

        validateToolFragmentsDoNotFork(element, activity);

        activity.addBuiltInListener(PvmEvent.EVENTNAME_START, subprocessEntryListener);
        activity.setActivityBehavior(
                new AgentAdHocSubProcessActivityBehavior(subprocessToolCompletionListener));
    }

    private boolean isExplicitAutoCompleteTrue(Element element) {
        String attr = element.attributeNS(BpmnParse.FLUXNOVA_BPMN_EXTENSIONS_NS, "autoComplete");
        if (attr == null) {
            attr = element.attributeNS(BpmnParse.CAMUNDA_BPMN_EXTENSIONS_NS, "autoComplete");
        }
        if (attr == null) {
            attr = element.attribute("autoComplete");
        }
        return attr != null && "true".equalsIgnoreCase(attr.trim());
    }

    private void validateToolFragmentsDoNotFork(Element element, ActivityImpl adHocSubProcess) {
        List<ActivityImpl> children = adHocSubProcess.getActivities();
        if (children == null || children.isEmpty()) {
            return;
        }

        Map<ActivityImpl, List<ActivityImpl>> boundaryEventsByAttachedActivity =
                indexBoundaryEvents(adHocSubProcess, children);

        for (ActivityImpl child : children) {
            if (!AdHocSubProcessValidationHelper.isStartableActivityInAdHocScope(adHocSubProcess, child)) {
                continue;
            }
            validateFragmentDoesNotFork(element, adHocSubProcess, child, boundaryEventsByAttachedActivity);
        }
    }

    private Map<ActivityImpl, List<ActivityImpl>> indexBoundaryEvents(
            ActivityImpl adHocSubProcess, List<ActivityImpl> children) {
        Map<ActivityImpl, List<ActivityImpl>> byAttached = new IdentityHashMap<>();
        for (ActivityImpl child : children) {
            if (child.getEventScope() instanceof ActivityImpl attachedTo && attachedTo != adHocSubProcess) {
                byAttached.computeIfAbsent(attachedTo, ignored -> new ArrayList<>()).add(child);
            }
        }
        return byAttached;
    }

    private void validateFragmentDoesNotFork(
            Element adHocElement,
            ActivityImpl adHocSubProcess,
            ActivityImpl starter,
            Map<ActivityImpl, List<ActivityImpl>> boundaryEventsByAttachedActivity) {
        String adHocId = adHocElement.attribute("id");
        String starterId = starter.getId();

        Set<PvmActivity> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Queue<PvmActivity> queue = new ArrayDeque<>();
        queue.add(starter);

        while (!queue.isEmpty()) {
            PvmActivity current = queue.poll();
            if (current == null || !visited.add(current)) {
                continue;
            }

            Object rawType = current.getProperty("type");
            String type = rawType instanceof String s ? s : null;

            if (ActivityTypes.GATEWAY_PARALLEL.equals(type)
                    || ActivityTypes.GATEWAY_INCLUSIVE.equals(type)) {
                throw new BpmnParseException(
                        "Tool '" + starterId + "' in agent ad-hoc subprocess '" + adHocId
                                + "' reaches " + type + " '" + current.getId()
                                + "', which forks execution inside the ad-hoc scope."
                                + EMBEDDED_SUBPROCESS_GUIDANCE,
                        adHocElement);
            }

            if (hasForkingOutgoingTransitions(current, type)) {
                throw new BpmnParseException(
                        "Tool '" + starterId + "' in agent ad-hoc subprocess '" + adHocId
                                + "' has activity '" + current.getId()
                                + "' with multiple outgoing sequence flows that can fork execution."
                                + EMBEDDED_SUBPROCESS_GUIDANCE,
                        adHocElement);
            }

            if (current instanceof ActivityImpl currentImpl) {
                for (ActivityImpl boundary :
                        boundaryEventsByAttachedActivity.getOrDefault(currentImpl, List.of())) {
                    if (boundary.getActivityStartBehavior()
                            == ActivityStartBehavior.CONCURRENT_IN_FLOW_SCOPE) {
                        throw new BpmnParseException(
                                "Tool '" + starterId + "' in agent ad-hoc subprocess '" + adHocId
                                        + "' has non-interrupting boundary event '" + boundary.getId()
                                        + "' attached to '" + current.getId()
                                        + "', which forks execution inside the ad-hoc scope."
                                        + EMBEDDED_SUBPROCESS_GUIDANCE,
                                adHocElement);
                    }
                    queue.add(boundary);
                }
            }

            List<PvmTransition> outgoing = current.getOutgoingTransitions();
            if (outgoing != null) {
                for (PvmTransition transition : outgoing) {
                    if (transition != null && transition.getDestination() != null) {
                        queue.add(transition.getDestination());
                    }
                }
            }
        }
    }

    private boolean hasForkingOutgoingTransitions(PvmActivity activity, String type) {
        if (ActivityTypes.GATEWAY_EXCLUSIVE.equals(type)
                || ActivityTypes.GATEWAY_EVENT_BASED.equals(type)) {
            return false;
        }
        List<PvmTransition> outgoing = activity.getOutgoingTransitions();
        if (outgoing == null || outgoing.size() <= 1) {
            return false;
        }
        Object rawDefault = activity.getProperty("default");
        String defaultFlowId = rawDefault instanceof String s ? s : null;

        int nonDefaultCount = 0;
        for (PvmTransition transition : outgoing) {
            if (transition == null) {
                continue;
            }
            if (defaultFlowId != null && defaultFlowId.equals(transition.getId())) {
                continue;
            }
            nonDefaultCount++;
            if (nonDefaultCount > 1) {
                return true;
            }
        }
        return false;
    }
}
