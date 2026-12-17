package org.finos.fluxnova.bpm.engine.ai.a2a.agentic;

import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardCache;
import org.finos.fluxnova.bpm.engine.ai.a2a.discovery.AgentCardPrefetcher;
import org.finos.fluxnova.bpm.engine.ai.a2a.engine.A2aRemoteCallParseListener;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.A2aRemoteCallConfig;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentCard;
import org.finos.fluxnova.bpm.engine.ai.a2a.model.AgentSkill;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolCatalogue;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolEntry;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ActivityImpl;
import org.finos.fluxnova.bpm.engine.impl.pvm.process.ProcessDefinitionImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Tests how {@code a2a-remote} tools are described to the LLM through the agentic
 * subprocess extension points: {@link A2aToolEntryContributor} at catalogue build time and
 * {@link A2aToolCatalogueEnricher} per turn for EL URLs. Only the cache is read; missing
 * cards are prefetched in the background.
 */
class A2aAgenticToolDescriptionTest {

    private static final String AML_BASE = "http://localhost:8085/aml-agent";
    private static final String AML_URL = AML_BASE + "/tasks/send";

    private AgentCardCache cache;
    private AgentCardPrefetcher prefetcher;
    private ProcessDefinitionImpl definition;

    @BeforeEach
    void setUp() {
        cache = mock(AgentCardCache.class);
        prefetcher = mock(AgentCardPrefetcher.class);
        definition = new ProcessDefinitionImpl("proc:1");
        when(cache.getCached(anyString())).thenReturn(Optional.empty());
    }

    private ActivityImpl a2aActivity(String id, A2aRemoteCallConfig config) {
        ActivityImpl activity = definition.createActivity(id);
        activity.setProperty("name", "AML Activity");
        activity.setProperty("documentation", "BPMN docs.");
        activity.setProperty(A2aRemoteCallParseListener.CONFIG_PROPERTY_KEY, config);
        return activity;
    }

    private static AgentToolEntry defaultEntry(ActivityImpl activity) {
        return new AgentToolEntry(activity.getId(), "AML Activity", "BPMN docs.", Set.of("caseId"), Set.of("verdict"));
    }

    private static AgentCard card(String name, String description, AgentSkill... skills) {
        return new AgentCard(name, description, null, "0.3.0", List.of(skills));
    }

    @Nested
    class Contributor {

        private A2aToolEntryContributor contributor;

        @BeforeEach
        void setUpContributor() {
            contributor = new A2aToolEntryContributor(cache, prefetcher);
        }

        @Test
        void ignoresActivitiesWithoutA2aConfig() {
            ActivityImpl plain = definition.createActivity("plain");

            assertTrue(contributor.contribute(plain, defaultEntry(plain)).isEmpty());
        }

        @Test
        void describesRemoteAgentWithPromptSchema_andKeepsReadsWrites() {
            ActivityImpl activity = a2aActivity("aml", new A2aRemoteCallConfig(
                    AML_URL, null, "AML Agent", "Investigates AML alerts.", "aml-agent"));

            AgentToolEntry entry = contributor.contribute(activity, defaultEntry(activity)).orElseThrow();

            assertEquals("AML Agent", entry.name());
            assertEquals("Investigates AML alerts.", entry.description());
            assertEquals(RemoteAgentDescriptions.PROMPT_INPUT_SCHEMA, entry.inputSchema());
            assertEquals(Set.of("caseId"), entry.reads());
            assertEquals(Set.of("verdict"), entry.writes());
        }

        @Test
        void appendsCachedCardSkills_usingCardBaseUrl() {
            when(cache.getCached(AML_BASE)).thenReturn(Optional.of(card("aml", "Card desc.",
                    new AgentSkill("screening", "Screens transactions"),
                    new AgentSkill("pep-check", "Checks PEP lists"))));
            ActivityImpl activity = a2aActivity("aml", new A2aRemoteCallConfig(
                    AML_URL, null, "AML Agent", "Investigates AML alerts.", "aml-agent"));

            AgentToolEntry entry = contributor.contribute(activity, defaultEntry(activity)).orElseThrow();

            assertEquals("Investigates AML alerts.\nSkills:\n"
                    + "  - screening: Screens transactions\n"
                    + "  - pep-check: Checks PEP lists", entry.description());
            verifyNoInteractions(prefetcher);
        }

        @Test
        void usesCardNameAndDescription_whenConfigHasNone() {
            when(cache.getCached(AML_BASE)).thenReturn(Optional.of(card("aml-agent", "Card desc.")));
            ActivityImpl activity = a2aActivity("aml", new A2aRemoteCallConfig(AML_URL, null, null, null));

            AgentToolEntry entry = contributor.contribute(activity, defaultEntry(activity)).orElseThrow();

            assertEquals("aml-agent", entry.name());
            assertEquals("Card desc.", entry.description());
        }

        @Test
        void cardNotCachedYet_fallsBackToBpmn_andPrefetchesWithoutBlocking() {
            ActivityImpl activity = a2aActivity("aml", new A2aRemoteCallConfig(AML_URL, null, null, null, "aml-agent"));

            AgentToolEntry entry = contributor.contribute(activity, defaultEntry(activity)).orElseThrow();

            assertEquals("AML Activity", entry.name());
            assertEquals("BPMN docs.", entry.description());
            verify(prefetcher).prefetch(AML_URL, "aml-agent");
            verify(cache, never()).getOrFetch(any(), any());
        }

        @Test
        void elUrl_isLeftToTheEnricher() {
            ActivityImpl activity = a2aActivity("aml", new A2aRemoteCallConfig("${amlAgentUrl}", null, "AML", "Desc."));

            AgentToolEntry entry = contributor.contribute(activity, defaultEntry(activity)).orElseThrow();

            assertEquals("Desc.", entry.description());
            verifyNoInteractions(prefetcher);
            verify(cache, never()).getCached(any());
        }
    }

    @Nested
    class Enricher {

        private A2aToolCatalogueEnricher enricher;
        private Map<String, String> variables;

        @BeforeEach
        void setUpEnricher() {
            enricher = new A2aToolCatalogueEnricher(cache, prefetcher);
            variables = Map.of("${amlAgentUrl}", AML_URL, "${amlRef}", "aml-agent");
        }

        private AgentToolCatalogue enrich(AgentToolCatalogue catalogue) {
            return enricher.enrich(catalogue, definition::findActivity, variables::get);
        }

        private AgentToolCatalogue catalogueOf(ActivityImpl... activities) {
            return new AgentToolCatalogue("proc:1", "scope",
                    java.util.Arrays.stream(activities).map(A2aAgenticToolDescriptionTest::defaultEntry).toList());
        }

        @Test
        void elUrl_resolvedPerTurn_usesCachedCard() {
            when(cache.getCached(AML_BASE)).thenReturn(Optional.of(card("aml-agent", "Card desc.",
                    new AgentSkill("screening", "Screens transactions"))));
            ActivityImpl activity = a2aActivity("aml",
                    new A2aRemoteCallConfig("${amlAgentUrl}", null, null, null, "${amlRef}"));

            AgentToolCatalogue enriched = enrich(catalogueOf(activity));

            AgentToolEntry entry = enriched.tools().get(0);
            assertEquals("aml-agent", entry.name());
            assertEquals("Card desc.\nSkills:\n  - screening: Screens transactions", entry.description());
        }

        @Test
        void elUrl_cardNotCached_keepsEntryAndPrefetchesResolvedUrl() {
            ActivityImpl activity = a2aActivity("aml",
                    new A2aRemoteCallConfig("${amlAgentUrl}", null, null, null, "${amlRef}"));
            AgentToolCatalogue catalogue = catalogueOf(activity);

            assertSame(catalogue, enrich(catalogue));
            verify(prefetcher).prefetch(AML_URL, "aml-agent");
            verify(cache, never()).getOrFetch(any(), any());
        }

        @Test
        void literalUrlAndPlainTools_areLeftUnchanged() {
            ActivityImpl literal = a2aActivity("literal", new A2aRemoteCallConfig(AML_URL, null, "AML", "Desc."));
            ActivityImpl plain = definition.createActivity("plain");
            AgentToolCatalogue catalogue = catalogueOf(literal, plain);

            assertSame(catalogue, enrich(catalogue));
            verifyNoInteractions(prefetcher);
        }

        @Test
        void unresolvableExpression_keepsEntry() {
            ActivityImpl activity = a2aActivity("aml", new A2aRemoteCallConfig("${unknown}", null, "AML", "Desc."));
            AgentToolCatalogue catalogue = catalogueOf(activity);

            AgentToolCatalogue enriched = enricher.enrich(catalogue, definition::findActivity, value -> {
                throw new IllegalStateException("Unknown property used in expression: " + value);
            });

            assertSame(catalogue, enriched);
        }
    }

    @Nested
    class Skills {

        @Test
        void formatSkills_skipsBlankSkills_andOmitsHeaderWhenAllBlank() {
            assertNull(RemoteAgentDescriptions.formatSkills(List.of(new AgentSkill("", ""), new AgentSkill(" ", null))));
            assertEquals("Skills:\n  - only description",
                    RemoteAgentDescriptions.formatSkills(List.of(new AgentSkill(null, "only description"))));
        }
    }
}
