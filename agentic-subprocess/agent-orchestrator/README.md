# agent-orchestrator

Drives the per-turn loop for an agentic subprocess: calls the LLM, dispatches the tool activities it requests, collects the results, and repeats until the model returns no further tool calls, at which point the scope is completed.

## Responsibilities

- Registers a BPMN parse listener that validates and configures ad-hoc subprocesses annotated with `agent:config`
- Fires an asynchronous job on scope entry that begins the first LLM turn
- Fires an asynchronous job when each triggered tool fragment completes that feeds the result back and, once all pending tools are done, drives the next turn
- Manages per-execution agent state (conversation history, pending tool calls, result buffer) as process-local variables
- Completes the scope when the LLM returns a response with no tool calls

## Prerequisites

- `agent-config` must be on the classpath
- `agent-tool-context-discovery` must be on the classpath
- `agent-llm-connector` must be on the classpath (provides `LlmService`)
- `agent-tool-invocation` must be on the classpath (provides `ToolInvocationService`)

## Installation

```xml
<dependency>
    <groupId>org.finos.fluxnova.bpm</groupId>
    <artifactId>fluxnova-engine-plugins-ai-agent-orchestrator</artifactId>
</dependency>
```

Spring Boot auto-configuration activates automatically when `RuntimeService`, `LlmService`, and `ToolInvocationService` beans are all present. No further setup is required.

## How It Works

### At deployment

`AdHocAgentOrchestrationParseListener` scans ad-hoc subprocesses for `agent:config`. On each matching ad-hoc subprocess it validates the BPMN model and configures:

- A **start listener** (`AgentSubprocessEntryListener`) that enqueues the first orchestration job when the scope is entered
- A **custom activity behaviour** (`AgentAdHocSubProcessActivityBehavior`, a subclass of `AdHocSubProcessActivityBehavior`) that overrides `isAutoCompleteEnabled` to keep the ad-hoc subprocess open between LLM turns, and overrides `concurrentChildExecutionEnded` to notify `SubprocessToolCompletionListener` when a triggered child execution finishes its tool fragment

### Modelling rules

- **`autoComplete` does not need to be set:** `AgentAdHocSubProcessActivityBehavior` disables ad-hoc auto-completion by default so the scope remains active while awaiting the next LLM turn, whether `autoComplete` is omitted, set to `false`, or combined with a `<completionCondition>` (which is still evaluated normally when a child execution ends). Explicitly setting `autoComplete="true"` is rejected at deployment time.
- **A tool whose path forks must be wrapped in an embedded subprocess (`<subProcess>`):** Tool completion fires when the child execution started in the ad-hoc scope ends. Multi-step chains, exclusive or event-based gateways, interrupting boundary events, and loops are supported directly, whereas constructs that fork execution within the ad-hoc scope (parallel or inclusive gateways, activities with multiple non-default outgoing sequence flows, or non-interrupting boundary events) are rejected at deployment time. Wrap any tool with internal parallel or forking paths in an embedded `<subProcess>` so the ad-hoc subprocess tracks a single child execution.

### Per-turn loop

```mermaid
flowchart TD
    A[Scope entered] --> B[AgentSubprocessEntryListener\nenqueues entry job]
    B --> C[AgentOrchestrationJobHandler\nresolves config, catalogue, context]
    C --> D[LlmService.call]
    D --> E{Tool calls\nrequested?}
    E -- no  --> F[AgentTerminationHandler.complete\nscope completes]
    E -- yes --> G[ToolInvocationService.invoke\nfor each tool]
    G --> H[Tool fragments run]
    H --> I[AgentAdHocSubProcessActivityBehavior\nnotifies SubprocessToolCompletionListener\nwhen child execution ends]
    I --> J{All pending\ntools done?}
    J -- no  --> K[Buffer result, wait]
    J -- yes --> C

    style A fill:#e1f5ff
    style F fill:#e8f5e9
    style K fill:#fff4e1
```

### State variables

The orchestrator stores all transient state as process-local variables on the scope execution. No external storage is required.

| Variable | Description |
|---|---|
| `_agentConversationHistory` | JSON-serialised list of conversation turns |
| `_agentPendingToolCalls` | JSON-serialised set of tool-call ids awaiting completion |
| `_agentToolResultBuffer` | JSON-serialised list of results received since the last LLM call |
| `_agentToolCallQueue` | JSON-serialised list of queued tool calls |

## Customisation

### Termination strategy

`AgentTerminationHandler` is an interface. Register a Spring bean to replace the default `AdHocSubprocessTerminator` with a different scope completion strategy:

```java
@Bean
public AgentTerminationHandler myTerminationHandler() {
    return scopeExecutionId -> { /* custom completion logic */ };
}
```

## Key Classes

| Class | Package | Role |
|---|---|---|
| `AgentOrchestrationJobHandler` | `...orchestrator.job` | Job handler that drives a single orchestration turn |
| `AgentStateManager` | `...orchestrator.state` | Reads and writes per-execution agent state as process variables |
| `AgentSubprocessEntryListener` | `...orchestrator.engine` | Execution listener that enqueues the first job on scope entry |
| `AgentAdHocSubProcessActivityBehavior` | `...orchestrator.engine` | `AdHocSubProcessActivityBehavior` subclass that disables `autoComplete` and notifies `SubprocessToolCompletionListener` on `concurrentChildExecutionEnded` |
| `SubprocessToolCompletionListener` | `...orchestrator.engine` | Listener invoked when a triggered child execution ends to enqueue a tool-completion job |
| `AdHocAgentOrchestrationParseListener` | `...orchestrator.engine` | BPMN parse listener that validates tool fragments and installs the entry listener and custom ad-hoc behaviour at deployment |
| `AgentTerminationHandler` | `...orchestrator.service` | Interface for completing the scope when the loop ends |
| `AdHocSubprocessTerminator` | `...orchestrator.service` | Default termination handler; calls `completeAdHocSubProcess` |
| `AgentOrchestrationConfig` | `...orchestrator.model` | Job handler configuration distinguishing entry from tool-completion steps |
| `ToolResult` | `...orchestrator.model` | Outcome of a single tool activity execution |
| `AgentOrchestratorEnginePlugin` | `...orchestrator.engine` | `ProcessEnginePlugin` that registers the parse listener |
| `AgentOrchestratorAutoConfiguration` | `...orchestrator.autoconfigure` | Spring Boot auto-configuration |
