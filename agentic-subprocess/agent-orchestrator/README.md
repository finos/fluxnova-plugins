# agent-orchestrator

Drives the per-turn loop for an agentic subprocess: calls the LLM, dispatches the tool activities it requests, collects the results, and repeats until the model returns no further tool calls, at which point the scope is completed.

## Responsibilities

- Registers a BPMN parse listener that attaches execution listeners to ad-hoc subprocesses annotated with `agent:config`
- Fires an asynchronous job on scope entry that begins the first LLM turn
- Fires an asynchronous job on each tool activity completion that feeds the result back and, once all pending tools are done, drives the next turn
- Manages per-execution agent state (conversation history, pending tool calls, result buffer) as process-local variables
- Completes the scope when the LLM returns a response with no tool calls, storing the LLM's final answer as a process-instance variable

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
    E -- no  --> F[store final answer as elementId + Result\nAgentTerminationHandler.complete\nscope completes]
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

### Agent result variable

When the LLM returns a response with no tool calls, the orchestrator stores that response's text on the **process instance** before completing the scope, so downstream activities can read it:

| Variable | Scope | Type | Description |
|---|---|---|---|
| `{agentElementId}Result` | Process instance | String | The LLM's final answer, e.g. `agentInvestigationResult` for `<adHocSubProcess id="agentInvestigation">` |

This follows the same `{activityId}Result` convention as A2A remote agent results (e.g. `amlAgentResult`). The value is the model's final reply as plain text; the plugin does not parse or validate it. If your prompts instruct the model to answer in a specific format (for example, "finish with a single line of JSON"), that format appears in this variable and can be parsed by downstream activities. Models do not always follow format instructions exactly, so downstream parsing should handle unexpected text. The variable is not set when the scope ends without an LLM call (for example, an empty tool catalogue).

```java
String verdict = (String) runtimeService.getVariable(processInstanceId, "agentInvestigationResult");
```

### Remote agent tools

When the LLM calls a remote A2A agent tool, the orchestrator resolves the task's `url` and `agent-ref` (EL expressions are evaluated against the scope execution) and starts an A2A invocation job against the full resolved URL.

If the URL or `agent-ref` cannot be resolved (for example `${amlAgentUrl}` and the variable is not set), or the URL resolves to blank, the failure is reported to the LLM as a tool error and the turn continues. The orchestrator does not throw in that case: throwing would roll back the whole turn, including the LLM call, and the job retries would repeat that paid call before ending in an incident. The LLM receives the text `error: Cannot resolve URL or agentRef for remote agent '<id>': <reason>` as the tool result.

For tools whose URL is an EL expression, the agent card name, description and skills are added to the tool description on every turn by `RemoteAgentToolEnricher` (see `agent-tool-context-discovery`).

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
