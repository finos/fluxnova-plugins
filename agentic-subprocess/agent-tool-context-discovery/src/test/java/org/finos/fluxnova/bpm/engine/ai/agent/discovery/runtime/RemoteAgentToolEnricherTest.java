package org.finos.fluxnova.bpm.engine.ai.agent.discovery.runtime;

import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardCache;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aRemoteCallConfig;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentSkill;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolCatalogue;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolEntry;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolType;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ProcessDefinitionImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RemoteAgentToolEnricherTest {

    private static final String AML_ENDPOINT = "http://localhost:8085/ai-agents/aml-agent/tasks/send";
    private static final String AML_CARD_BASE = "http://localhost:8085/ai-agents/aml-agent";

    private AgentCardCache cardCache;
    private RemoteAgentToolEnricher enricher;
    private ProcessDefinitionImpl procDef;
    private ActivityImpl scope;
    private final Map<String, ActivityImpl> activities = new HashMap<>();
    private final Map<String, String> variables = new HashMap<>();

    private final Function<String, ActivityImpl> lookup = activities::get;
    /** Minimal EL stand-in: resolves "${name}" from {@link #variables}, fails if missing. */
    private final UnaryOperator<String> resolver = value -> {
        String name = value.substring(2, value.length() - 1);
        if (!variables.containsKey(name)) {
            throw new IllegalStateException("Unknown property used in expression: " + value);
        }
        return variables.get(name);
    };

    @BeforeEach
    void setUp() {
        cardCache = mock(AgentCardCache.class);
        enricher = new RemoteAgentToolEnricher(cardCache);
        procDef = new ProcessDefinitionImpl("proc:1");
        scope = procDef.createActivity("adHocScope");
        activities.clear();
        variables.clear();
    }

    private AgentToolEntry remoteTool(String id, A2aRemoteCallConfig config, String baseName, String baseDescription) {
        ActivityImpl activity = scope.createActivity(id);
        activity.setProperty("name", "Activity " + id);
        activity.setProperty("a2aRemoteCallConfig", config);
        activities.put(id, activity);
        return new AgentToolEntry(id, baseName, baseDescription, Set.of("alert"), Set.of("result"),
                AgentToolType.REMOTE_AGENT);
    }

    private static AgentCard card(String... skills) {
        return new AgentCard("aml-agent", "Card description.", null, "0.3.0",
                Arrays.stream(skills).map(s -> new AgentSkill(s, s + " skill")).toList());
    }

    private static AgentToolCatalogue catalogue(AgentToolEntry... entries) {
        return new AgentToolCatalogue("proc:1", "adHocScope", List.of(entries));
    }

    @Test
    void elUrl_isResolvedAgainstExecution_andSkillsAreAppended() {
        variables.put("amlAgentUrl", AML_ENDPOINT);
        AgentToolEntry entry = remoteTool("amlAgent",
                new A2aRemoteCallConfig("${amlAgentUrl}", null, "AML Investigation Agent",
                        "Investigates AML alerts.", "aml-agent"),
                "AML Investigation Agent", "Investigates AML alerts.");
        when(cardCache.getOrFetch(AML_CARD_BASE, "aml-agent")).thenReturn(Optional.of(card("AML Investigation")));

        AgentToolCatalogue result = enricher.enrich(catalogue(entry), lookup, resolver);

        AgentToolEntry enriched = result.findById("amlAgent").orElseThrow();
        assertEquals("AML Investigation Agent", enriched.name());
        assertEquals("Investigates AML alerts.\nSkills:\n  - AML Investigation: AML Investigation skill",
                enriched.description());
        // identity, IO mapping and type are preserved for dispatch
        assertEquals(AgentToolType.REMOTE_AGENT, enriched.type());
        assertEquals(Set.of("alert"), enriched.reads());
        assertEquals(Set.of("result"), enriched.writes());
        verify(cardCache).getOrFetch(AML_CARD_BASE, "aml-agent");
    }

    @Test
    void elAgentRef_isResolvedToo() {
        variables.put("amlAgentUrl", AML_CARD_BASE);
        variables.put("ref", "aml-agent");
        AgentToolEntry entry = remoteTool("amlAgent",
                new A2aRemoteCallConfig("${amlAgentUrl}", null, "AML", "Desc.", "${ref}"), "AML", "Desc.");
        when(cardCache.getOrFetch(AML_CARD_BASE, "aml-agent")).thenReturn(Optional.of(card("screening")));

        enricher.enrich(catalogue(entry), lookup, resolver);

        verify(cardCache).getOrFetch(AML_CARD_BASE, "aml-agent");
    }

    @Test
    void cardNameAndDescription_usedWhenConfigHasNone() {
        variables.put("amlAgentUrl", AML_ENDPOINT);
        AgentToolEntry entry = remoteTool("amlAgent",
                new A2aRemoteCallConfig("${amlAgentUrl}", null, null, null), "Activity amlAgent", null);
        when(cardCache.getOrFetch(AML_CARD_BASE, null)).thenReturn(Optional.of(card("screening")));

        AgentToolEntry enriched = enricher.enrich(catalogue(entry), lookup, resolver)
                .findById("amlAgent").orElseThrow();

        assertEquals("aml-agent", enriched.name());
        assertEquals("Card description.\nSkills:\n  - screening: screening skill", enriched.description());
    }

    @Test
    void updatedCard_isReflectedOnNextTurn_withoutCatalogueInvalidation() {
        variables.put("amlAgentUrl", AML_ENDPOINT);
        AgentToolEntry entry = remoteTool("amlAgent",
                new A2aRemoteCallConfig("${amlAgentUrl}", null, "AML", "Desc."), "AML", "Desc.");
        when(cardCache.getOrFetch(AML_CARD_BASE, null))
                .thenReturn(Optional.of(card("screening")))
                .thenReturn(Optional.of(card("screening", "pep-check")));
        AgentToolCatalogue cached = catalogue(entry);

        String turn1 = enricher.enrich(cached, lookup, resolver).findById("amlAgent").orElseThrow().description();
        String turn2 = enricher.enrich(cached, lookup, resolver).findById("amlAgent").orElseThrow().description();

        assertFalse(turn1.contains("pep-check"));
        assertTrue(turn2.contains("  - pep-check: pep-check skill"));
        // the shared cached catalogue is never mutated
        assertEquals("Desc.", cached.findById("amlAgent").orElseThrow().description());
    }

    @Test
    void perInstanceUrls_resolveToDifferentCards() {
        AgentToolEntry entry = remoteTool("amlAgent",
                new A2aRemoteCallConfig("${amlAgentUrl}", null, "AML", "Desc."), "AML", "Desc.");
        when(cardCache.getOrFetch("http://eu/agent", null)).thenReturn(Optional.of(card("eu-skill")));
        when(cardCache.getOrFetch("http://us/agent", null)).thenReturn(Optional.of(card("us-skill")));
        AgentToolCatalogue cached = catalogue(entry);

        variables.put("amlAgentUrl", "http://eu/agent/tasks/send");
        String eu = enricher.enrich(cached, lookup, resolver).findById("amlAgent").orElseThrow().description();
        variables.put("amlAgentUrl", "http://us/agent/tasks/send");
        String us = enricher.enrich(cached, lookup, resolver).findById("amlAgent").orElseThrow().description();

        assertTrue(eu.contains("eu-skill"));
        assertTrue(us.contains("us-skill"));
    }

    @Test
    void literalUrl_isLeftUntouched_becauseBuilderAlreadyEnrichedIt() {
        AgentToolEntry entry = remoteTool("amlAgent",
                new A2aRemoteCallConfig(AML_ENDPOINT, null, "AML", "Desc."), "AML", "Desc.");
        AgentToolCatalogue cached = catalogue(entry);

        assertSame(cached, enricher.enrich(cached, lookup, resolver));
        verifyNoInteractions(cardCache);
    }

    @Test
    void bpmnActivityTools_areLeftUntouched() {
        AgentToolEntry bpmn = new AgentToolEntry("enrich", "Enrich", "Enriches data.", Set.of(), Set.of());
        AgentToolCatalogue cached = catalogue(bpmn);

        assertSame(cached, enricher.enrich(cached, lookup, resolver));
        verifyNoInteractions(cardCache);
    }

    @Test
    void unresolvableExpression_keepsOriginalEntry() {
        AgentToolEntry entry = remoteTool("amlAgent",
                new A2aRemoteCallConfig("${missingVar}", null, "AML", "Desc."), "AML", "Desc.");
        AgentToolCatalogue cached = catalogue(entry);

        AgentToolCatalogue result = assertDoesNotThrow(() -> enricher.enrich(cached, lookup, resolver));

        assertSame(cached, result);
        verifyNoInteractions(cardCache);
    }

    @Test
    void blankResolvedUrl_keepsOriginalEntry() {
        variables.put("amlAgentUrl", " ");
        AgentToolEntry entry = remoteTool("amlAgent",
                new A2aRemoteCallConfig("${amlAgentUrl}", null, "AML", "Desc."), "AML", "Desc.");
        AgentToolCatalogue cached = catalogue(entry);

        assertSame(cached, enricher.enrich(cached, lookup, resolver));
        verifyNoInteractions(cardCache);
    }

    @Test
    void cardUnavailable_keepsOriginalEntry() {
        variables.put("amlAgentUrl", AML_ENDPOINT);
        AgentToolEntry entry = remoteTool("amlAgent",
                new A2aRemoteCallConfig("${amlAgentUrl}", null, "AML", "Desc."), "AML", "Desc.");
        when(cardCache.getOrFetch(AML_CARD_BASE, null)).thenReturn(Optional.empty());
        AgentToolCatalogue cached = catalogue(entry);

        assertSame(cached, enricher.enrich(cached, lookup, resolver));
    }

    @Test
    void missingActivityOrConfig_keepsOriginalEntry() {
        AgentToolEntry orphan = new AgentToolEntry("ghost", "Ghost", "d", Set.of(), Set.of(),
                AgentToolType.REMOTE_AGENT);
        ActivityImpl noConfig = scope.createActivity("noConfig");
        activities.put("noConfig", noConfig);
        AgentToolEntry withoutConfig = new AgentToolEntry("noConfig", "N", "d", Set.of(), Set.of(),
                AgentToolType.REMOTE_AGENT);
        AgentToolCatalogue cached = catalogue(orphan, withoutConfig);

        assertSame(cached, enricher.enrich(cached, lookup, resolver));
        verifyNoInteractions(cardCache);
    }

    @Test
    void mixedCatalogue_onlyElRemoteEntriesChange_orderPreserved() {
        variables.put("amlAgentUrl", AML_ENDPOINT);
        AgentToolEntry bpmn = new AgentToolEntry("enrich", "Enrich", "Enriches data.", Set.of(), Set.of());
        AgentToolEntry literal = remoteTool("kyc",
                new A2aRemoteCallConfig("http://kyc/agent", null, "KYC", "KYC desc."), "KYC", "KYC desc.");
        AgentToolEntry el = remoteTool("amlAgent",
                new A2aRemoteCallConfig("${amlAgentUrl}", null, "AML", "Desc."), "AML", "Desc.");
        when(cardCache.getOrFetch(AML_CARD_BASE, null)).thenReturn(Optional.of(card("screening")));

        AgentToolCatalogue result = enricher.enrich(catalogue(bpmn, literal, el), lookup, resolver);

        assertEquals(List.of("enrich", "kyc", "amlAgent"),
                result.tools().stream().map(AgentToolEntry::elementId).toList());
        assertSame(bpmn, result.tools().get(0));
        assertSame(literal, result.tools().get(1));
        assertTrue(result.tools().get(2).description().contains("Skills:"));
        assertEquals("proc:1", result.processDefinitionId());
        assertEquals("adHocScope", result.elementId());
    }

    @Test
    void noCache_returnsCatalogueUnchanged() {
        RemoteAgentToolEnricher noCache = new RemoteAgentToolEnricher(null);
        variables.put("amlAgentUrl", AML_ENDPOINT);
        AgentToolEntry entry = remoteTool("amlAgent",
                new A2aRemoteCallConfig("${amlAgentUrl}", null, "AML", "Desc."), "AML", "Desc.");
        AgentToolCatalogue cached = catalogue(entry);

        assertSame(cached, noCache.enrich(cached, lookup, resolver));
    }
}
