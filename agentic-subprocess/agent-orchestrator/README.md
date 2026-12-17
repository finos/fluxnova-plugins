# agent-orchestrator

Drives the per-turn loop for an agentic subprocess: calls the LLM, dispatches the tool activities it requests, collects the results, and repeats until the model returns no further tool calls, at which point the scope is completed.

## Responsibilities

- Registers a BPMN parse listener that attaches execution listeners to ad-hoc subprocesses annotated with `agent:config`
- Fires an asynchronous job on scope entry that begins the first LLM turn
- Fires an asynchronous job on each tool activity completion that feeds the result back and, once all pending tools are done, drives the next turn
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

`AdHocAgentOrchestrationParseListener` scans subprocesses for `agent:config`. On each matching ad-hoc subprocess it attaches:

- A **start listener** (`AgentSubprocessEntryListener`) that enqueues the first orchestration job when the scope is entered
- An **end listener** (`SubprocessToolCompletionListener`) on each startable child activity that enqueues a tool-completion job when the activity finishes

### Per-turn loop

```mermaid
flowchart TD
    A[Scope entered] --> B[AgentSubprocessEntryListener\nenqueues entry job]
    B --> C[AgentOrchestrationJobHandler\nresolves config, catalogue, context]
    C --> D[LlmService.call]
    D --> E{Tool calls\nrequested?}
    E -- no  --> F[AgentTerminationHandler.complete\nscope completes]
    E -- yes --> G[ToolInvocationService.invoke\nfor each tool]
    G --> H[Activities run]
    H --> I[SubprocessToolCompletionListener\nenqueues completion job per activity]
    I --> J{All pending\ntools done?}
    J -- no  --> K[Buffer result, wait]
    J -- yes --> C

    style A fill:#e1f5ff
    style F fill:#e8f5e9
    style K fill:#fff4e1
```

### Tool activity contract

Every tool is a BPMN activity started with `RuntimeService#triggerAdHocActivities`, so history, listeners, I/O mappings, boundary events and incidents apply to it as to any activity. The orchestrator does not know about specific activity types; a plugin that provides a custom activity (for example a remote agent call) plugs in through this contract and the extension points of `agent-tool-context-discovery`.

The started activity receives these local variables (constants in `AgentToolVariables`):

| Variable | Set by | Description |
|---|---|---|
| `_agentToolCallId` | orchestrator | Correlation id of the LLM tool call |
| `_agentToolArguments` | orchestrator | Raw JSON arguments of the tool call; only set when the LLM sent arguments (tools declare their arguments through `AgentToolEntry#inputSchema`) |
| `_agentToolError` | activity | Optional. When set at activity end, the tool call is reported to the LLM as failed with this message (`error: <message>`) instead of succeeded |

An activity that cannot do its work can set `_agentToolError` and complete normally, so the agent can react to the failure, instead of raising a BPMN error or an incident.

### Per-turn catalogue enrichment

Beans implementing `AgentToolCatalogueEnricher` are applied, in order, to the resolved tool catalogue on every turn, against the scope execution. They are meant for tool descriptions that depend on the running instance, for example a description derived from an expression such as `${agentUrl}`. A failing enricher is logged and skipped, so the turn is not rolled back.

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
| `SubprocessToolCompletionListener` | `...orchestrator.engine` | Execution listener that enqueues a completion job when a tool activity ends |
| `AdHocAgentOrchestrationParseListener` | `...orchestrator.engine` | BPMN parse listener that attaches execution listeners at deployment |
| `AgentTerminationHandler` | `...orchestrator.service` | Interface for completing the scope when the loop ends |
| `AdHocSubprocessTerminator` | `...orchestrator.service` | Default termination handler; calls `completeAdHocSubProcess` |
| `AgentOrchestrationConfig` | `...orchestrator.model` | Job handler configuration distinguishing entry from tool-completion steps |
| `ToolResult` | `...orchestrator.model` | Outcome of a single tool activity execution |
| `AgentOrchestratorEnginePlugin` | `...orchestrator.engine` | `ProcessEnginePlugin` that registers the parse listener |
| `AgentOrchestratorAutoConfiguration` | `...orchestrator.autoconfigure` | Spring Boot auto-configuration |
