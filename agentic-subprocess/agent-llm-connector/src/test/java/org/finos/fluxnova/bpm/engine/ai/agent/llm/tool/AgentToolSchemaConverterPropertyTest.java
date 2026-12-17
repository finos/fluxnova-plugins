package org.finos.fluxnova.bpm.engine.ai.agent.llm.tool;

import net.jqwik.api.*;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolCatalogue;
import org.finos.fluxnova.bpm.engine.ai.agent.discovery.model.AgentToolEntry;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Property-based tests for {@link AgentToolSchemaConverter}'s input schema selection.
 */
class AgentToolSchemaConverterPropertyTest {

    private static final String EMPTY_OBJECT_SCHEMA = "{\"type\":\"object\",\"properties\":{}}";

    private final AgentToolSchemaConverter converter = new AgentToolSchemaConverter();

    /** A tool that declares an input schema is offered to the LLM with exactly that schema. */
    @Property
    void declaredInputSchemaIsUsedVerbatim(@ForAll("entriesWithSchema") AgentToolEntry entry) {
        ToolDefinition def = convertSingle(entry);

        assertThat(def.inputSchema()).isEqualTo(entry.inputSchema());
    }

    /** A tool without an input schema takes no arguments: the empty object schema is used. */
    @Property
    void missingInputSchemaFallsBackToEmptyObjectSchema(@ForAll("entriesWithoutSchema") AgentToolEntry entry) {
        ToolDefinition def = convertSingle(entry);

        assertThat(def.inputSchema()).isEqualTo(EMPTY_OBJECT_SCHEMA);
    }

    private ToolDefinition convertSingle(AgentToolEntry entry) {
        AgentToolCatalogue catalogue = new AgentToolCatalogue("proc-1", "scope-1", List.of(entry));
        List<ToolCallback> callbacks = converter.convert(catalogue);
        assertThat(callbacks).hasSize(1);
        return callbacks.get(0).getToolDefinition();
    }

    @Provide
    Arbitrary<AgentToolEntry> entriesWithSchema() {
        Arbitrary<String> propertyNames = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(15);
        Arbitrary<String> schemas = propertyNames.map(p ->
                "{\"type\":\"object\",\"properties\":{\"" + p + "\":{\"type\":\"string\"}},\"required\":[\"" + p + "\"]}");
        return Combinators.combine(elementIds(), names(), descriptions(), varSets(), schemas)
                .as((id, name, desc, vars, schema) -> new AgentToolEntry(id, name, desc, vars, vars, schema));
    }

    @Provide
    Arbitrary<AgentToolEntry> entriesWithoutSchema() {
        Arbitrary<String> noSchema = Arbitraries.of("", "   ").injectNull(0.6);
        return Combinators.combine(elementIds(), names(), descriptions(), varSets(), noSchema)
                .as((id, name, desc, vars, schema) -> new AgentToolEntry(id, name, desc, vars, vars, schema));
    }

    private Arbitrary<String> elementIds() {
        return Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(30);
    }

    private Arbitrary<String> names() {
        return Arbitraries.strings().alpha().ofMinLength(0).ofMaxLength(50).injectNull(0.1);
    }

    private Arbitrary<String> descriptions() {
        return Arbitraries.strings().alpha().ofMinLength(0).ofMaxLength(100).injectNull(0.1);
    }

    private Arbitrary<Set<String>> varSets() {
        return Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(15).set().ofMaxSize(5);
    }
}
