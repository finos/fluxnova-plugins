# a2a-remote-call

Calls remote agents over the A2A protocol (v0.3.0, JSON-RPC `message/send`) from a BPMN service task. A single mechanism covers two modes: a deterministic call in the main flow, and an agentic tool inside an ad-hoc subprocess driven by an LLM.

## Responsibilities

- Registers a BPMN parse listener that reads `<a2a-remote:config>` on service tasks with `camunda:type="a2a-remote"` and validates it at deployment time
- Executes deterministic remote calls in the main flow and stores the result in a process variable
- Exposes the same configuration to the agentic modules, so an `a2a-remote` task inside an ad-hoc subprocess is offered to the LLM as a tool
- Sends static authentication headers per agent (`bearer`, `api-key`, `none`)
- Fetches and caches remote agent cards

## Installation

```xml
<dependency>
    <groupId>org.finos.fluxnova.bpm</groupId>
    <artifactId>fluxnova-engine-plugins-ai-a2a-remote-call</artifactId>
</dependency>
```

Spring Boot auto-configuration activates automatically. All default beans are `@ConditionalOnMissingBean` and can be overridden.

## BPMN Reference

Declare the namespaces on the root `<definitions>` element:

```xml
xmlns:camunda="http://camunda.org/schema/1.0/bpmn"
xmlns:a2a-remote="http://fluxnova.finos.org/schema/1.0/ai/a2a-remote"
```

Mark the service task with `camunda:type="a2a-remote"` and add an `<a2a-remote:config>` element. A service task without `<a2a-remote:config>` is not handled by this plugin.

### Mode 1: Deterministic call (with `prompt`)

Use in the main flow. The engine calls the remote agent when the token reaches the task.

```xml
<bpmn:serviceTask id="callAmlAgent" name="Call AML Agent" camunda:type="a2a-remote">
  <bpmn:extensionElements>
    <a2a-remote:config url="http://localhost:8085"
                       prompt="${'Investigate transaction ' + transactionId}"
                       agent-ref="aml-agent"
                       name="AML Investigation Agent"
                       description="Investigates AML alerts" />
  </bpmn:extensionElements>
</bpmn:serviceTask>
```

On success the response text is stored in the process variable `{activityId}Result` (here `callAmlAgentResult`) and the task completes. On failure a `BpmnError` is thrown, which an error boundary event can catch.

### Mode 2: Agentic tool (without `prompt`)

Use inside an ad-hoc subprocess that carries an `agent:config`. Leave `prompt` out: the LLM supplies the message when it selects the task as a tool. `name` and `description` are shown to the LLM, so fill them in.

```xml
<bpmn:adHocSubProcess id="agentScope">
  <bpmn:extensionElements>
    <agent:config provider="openai" model="gpt-4" systemPrompt="You are a fraud analysis assistant." />
  </bpmn:extensionElements>

  <bpmn:serviceTask id="amlAgent" name="AML Investigation Agent" camunda:type="a2a-remote">
    <bpmn:extensionElements>
      <a2a-remote:config url="http://localhost:8085"
                         agent-ref="aml-agent"
                         name="AML Investigation Agent"
                         description="Investigates AML alerts" />
    </bpmn:extensionElements>
  </bpmn:serviceTask>
</bpmn:adHocSubProcess>
```

The orchestrator in `agentic-subprocess/agent-orchestrator` dispatches the call asynchronously and writes the result to `{activityId}Result` on the process instance.

A `prompt`-less task outside an agentic ad-hoc subprocess fails at runtime with the `a2a-remote-call-error` code (see Errors).

### Config attributes

| Attribute | Required | Description |
|---|---|---|
| `url` | Yes | Remote agent endpoint. The JSON-RPC request is POSTed to this URL as-is. Supports EL. A blank value fails deployment with a `BpmnParseException`. |
| `prompt` | No | Message sent to the agent. Present means deterministic mode. Supports EL. |
| `name` | No | Display name of the agent. Used in the tool catalogue in agentic mode. |
| `description` | No | Description shown to the LLM. A WARN is logged if blank. |
| `agent-ref` | No | Key used to look up auth config (`fluxnova.a2a.agents.<agent-ref>.auth.*`). A WARN is logged if blank, and no auth headers are sent. |
| `timeout` | No | Numeric value stored on the config. A non-numeric value is logged and ignored. It is not applied to the HTTP call. Use `fluxnova.a2a.timeout` for the read timeout. |

### EL support

`url` and `prompt` are evaluated as EL expressions against the current execution when the task runs, for example `url="${agentBaseUrl}"` or `prompt="${'Investigate ' + transactionId}"`.

### Result variable

The response text of a completed task is stored as `{activityId}Result`. Text parts of all artifacts are joined with a newline. A completed task without text artifacts yields an empty string.

### Errors

| Error code | Thrown when |
|---|---|
| `a2a-remote-call-error` | No config on the activity, no `prompt` in main-flow mode, HTTP or network failure, malformed response, JSON-RPC error, or a task state other than `completed`. |
| `a2a-auth-error` | The remote agent answers HTTP 401 or 403. |

Both are `BpmnError`s and can be caught by error boundary events:

```xml
<bpmn:boundaryEvent id="a2aErrorBoundary" attachedToRef="callAmlAgent">
  <bpmn:errorEventDefinition errorRef="Error_a2aRemoteCallError" />
</bpmn:boundaryEvent>

<bpmn:error id="Error_a2aRemoteCallError" errorCode="a2a-remote-call-error" />
```

## Application Properties

| Property | Default | Description |
|---|---|---|
| `fluxnova.a2a.timeout` | `30s` | Read timeout for agent invocations. Connect timeout is fixed at 5s. |
| `fluxnova.a2a.agent-card.ttl` | `PT5M` | Time-to-live of cached agent cards. A zero or negative value means cards never expire. |
| `fluxnova.a2a.agent-card.refresh-interval` | `PT5M` | Delay between background refresh runs (fixed delay, so runs never overlap). Each run re-fetches expired cards and retries cards whose first fetch failed. |
| `fluxnova.a2a.agents.<agent-ref>.auth.type` | `none` | `bearer`, `api-key` or `none`. |
| `fluxnova.a2a.agents.<agent-ref>.auth.token` | | Bearer token. Required for `bearer`. Sent as `Authorization: Bearer <token>`. |
| `fluxnova.a2a.agents.<agent-ref>.auth.header-name` | | Header name. Required for `api-key`. |
| `fluxnova.a2a.agents.<agent-ref>.auth.header-value` | | Header value. Required for `api-key`. |

### Authentication

Authentication is static configuration only. The plugin does not fetch, refresh or cache tokens. Missing bearer tokens or API-key header settings are rejected at startup by `A2aAuthConfigValidator`.

```yaml
fluxnova:
  a2a:
    timeout: 30s
    agents:
      aml-agent:
        auth:
          type: bearer
          token: ${AML_AGENT_TOKEN}
      vendor-agent:
        auth:
          type: api-key
          header-name: X-API-Key
          header-value: ${VENDOR_API_KEY}
      internal-agent:
        auth:
          type: none
```

To use another scheme (OAuth2 client credentials, vault lookup, token refresh), declare your own `A2aAuthProvider` bean. The default implementation backs off through `@ConditionalOnMissingBean`:

```java
@Bean
A2aAuthProvider a2aAuthProvider(TokenService tokens) {
    return agentRef -> Map.of("Authorization", "Bearer " + tokens.tokenFor(agentRef));
}
```

The provider is used for agent invocations and agent card requests.

### Agent card

Agent cards are fetched with `GET {baseUrl}/.well-known/agent-card.json`, using the same auth headers as invocations. Required fields are `name`, `description`, `protocolVersion` and a `skills` array. `url` is optional.

The card base URL is the configured agent URL with a trailing slash and a trailing `/tasks/send` or `/tasks/sendSubscribe` removed. For example `http://localhost:8085/ai-agents/aml-agent/tasks/send` reads its card from `http://localhost:8085/ai-agents/aml-agent/.well-known/agent-card.json`.

Cache behaviour:

- Cards are cached per base URL for the configured TTL.
- A background scheduler (`fluxnova.a2a.agent-card.refresh-interval`) re-fetches expired cards.
- If a re-fetch fails, the last known good card is kept and served, so a short outage of the remote agent does not remove its skills.
- If the very first fetch for a URL fails, nothing is cached, but the URL is remembered and retried on every scheduler run until it succeeds.
- When a re-fetched card differs from the cached one, or a previously failed fetch succeeds, registered `AgentCardCache.AgentCardChangeListener`s are notified. The agentic modules use this to rebuild their tool catalogues so the LLM sees the new skills.

## Key Classes

| Class | Role |
|---|---|
| `A2aRemoteCallPlugin` | `ProcessEnginePlugin` that registers the parse listener |
| `A2aRemoteCallParseListener` | Parses `<a2a-remote:config>` and attaches the behaviour |
| `A2aRemoteCallActivityBehaviour` | Runs the deterministic call and maps failures to `BpmnError` |
| `A2aInvocationService` | Sends the JSON-RPC `message/send` request and parses the response |
| `A2aAuthProvider` | Supplies auth headers per `agent-ref` |
| `AgentCardCache` | TTL cache of remote agent cards with stale fallback, retry of failed first fetches and change notification |
| `AgentCardRefreshScheduler` | Periodically calls `AgentCardCache.refreshAll()` |
| `A2aRemoteCallAutoConfiguration` | Spring Boot wiring |
