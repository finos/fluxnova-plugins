# a2a-remote-call

Calls remote agents over the A2A protocol from a BPMN service task, as a synchronous A2A v0.3.0 JSON-RPC `message/send` client (see [Protocol and auth support](#protocol-and-auth-support) for the supported subset). A single mechanism covers two modes: a deterministic call in the main flow, and an agentic tool inside an ad-hoc subprocess driven by an LLM.

## Responsibilities

- Registers a BPMN parse listener that reads `<a2a-remote:config>` on service tasks with `camunda:type="a2a-remote"` and validates it at deployment time
- Runs the remote call of an `a2a-remote` activity outside of any engine transaction and completes the activity through the normal engine path (see [How a call runs](#how-a-call-runs))
- Plugs into the agentic subprocess through its extension points, so an `a2a-remote` task inside an ad-hoc subprocess is offered to the LLM as a tool. The agentic subprocess does not depend on this module; the integration activates only when both are on the classpath
- Sends static authentication headers per agent (`bearer`, `api-key`, `none`)
- Fetches and caches remote agent cards in the background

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

Use in the main flow. When the token reaches the task, the call is scheduled; it is sent once the transaction commits, and the task waits for the response.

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

On success the response text is stored in the result variable (default `{activityId}Result`, here `callAmlAgentResult`) and the task completes. On failure a `BpmnError` is raised, which an error boundary event can catch.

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

The orchestrator starts the task like any other tool (`triggerAdHocActivities`). The tool is offered to the LLM with a `prompt` argument; the task sends the LLM's `prompt` (or the configured `prompt`, if the LLM sent none) to the remote agent. The response is stored in the result variable as in mode 1, and the tool call is reported to the LLM as completed. A failed call is reported to the LLM as a tool error (`error: <message>`) instead of a `BpmnError`, so the agent can react to it.

The tool description shown to the LLM is the configured `description` (falling back to the agent card description, then the BPMN documentation), followed by the skills on the agent card. URLs and `agent-ref`s may be EL expressions, for example `url="${amlAgentUrl}"` to configure the agent per environment; they are resolved against the running instance on every orchestration turn.

A `prompt`-less task outside an ad-hoc subprocess is rejected at deployment.

### Config attributes

| Attribute | Required | Description |
|---|---|---|
| `url` | Yes | Remote agent endpoint. The JSON-RPC request is POSTed to this URL as-is. Supports EL. A blank value fails deployment with a `BpmnParseException`. |
| `prompt` | No | Message sent to the agent. Present means deterministic mode. Supports EL. |
| `name` | No | Display name of the agent. Used in the tool catalogue in agentic mode. |
| `description` | No | Description shown to the LLM. A WARN is logged if blank. |
| `agent-ref` | No | Key used to look up auth config (`fluxnova.a2a.agents.<agent-ref>.auth.*`). If blank, a WARN is logged and no auth headers are sent. If set but not configured, the call is refused (`a2a-auth-error`), see [Authentication](#authentication). |
| `timeout` | No | Numeric value stored on the config. A non-numeric value is logged and ignored. It is not applied to the HTTP call. Use `fluxnova.a2a.timeout` for the read timeout. |
| `resultVariable` | No | Name of the variable that receives the response text. Defaults to `{activityId}Result`. |

### EL support

`url`, `prompt` and `agent-ref` are evaluated as EL expressions against the current execution when the task runs, for example `url="${agentBaseUrl}"` or `prompt="${'Investigate ' + transactionId}"`. An expression that cannot be resolved fails the task like any expression error (incident); for an agent tool it is reported to the LLM as a tool error.

### Result variable

The response text of a completed task is stored in the result variable (`resultVariable`, default `{activityId}Result`) with the same rules as the engine's `camunda:resultVariable`, so it can be mapped with an output parameter like any service task result:

```xml
<camunda:inputOutput>
  <camunda:outputParameter name="amlVerdict">${callAmlAgentResult}</camunda:outputParameter>
</camunda:inputOutput>
```

For a `Task` result, the text parts of all artifacts are joined with a newline; if the artifacts carry no text, the text of the task's status message is used. For a direct `Message` result, its text parts are used. A result without any text yields an empty string. Non-text parts (files, data) are ignored.

### How a call runs

The task never blocks an engine transaction:

1. When the token reaches the task, `url`, `prompt` and `agent-ref` are resolved and the task waits. Nothing is sent yet.
2. Only when that transaction commits is the request handed to a bounded thread pool (`fluxnova.a2a.max-concurrent-calls`). If the transaction rolls back, the remote agent is never called.
3. The HTTP call runs on the pool thread without any engine transaction or lock, so several remote calls of the same process instance run in parallel.
4. The outcome is stored on the waiting execution in a short transaction, together with a completion job.
5. The completion job completes the task: it stores the result variable and leaves (output mappings, listeners and history apply as for any task), or raises the `BpmnError`. If continuing the process after the task fails, only this job is retried and finally becomes an incident; the remote agent is not called again.

`asyncBefore` is therefore not needed on `a2a-remote` tasks. A call that is in flight when the application stops is lost and the task keeps waiting; model a timer boundary event on the task if that case must be handled.

### Errors

| Error code | Raised when |
|---|---|
| `a2a-remote-call-error` | The URL or prompt resolves to an empty value, HTTP or network failure, malformed response, JSON-RPC error, or a task state other than `completed` or `auth-required` (see [Protocol support](#protocol-and-auth-support)). The message includes the agent's status message when it sent one. |
| `a2a-auth-error` | The remote agent answers HTTP 401 or 403, reports the task state `auth-required`, or `agent-ref` names an agent without auth configuration. |

In the main flow both are `BpmnError`s and can be caught by error boundary events. For agent tools they are reported to the LLM instead.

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
| `fluxnova.a2a.max-concurrent-calls` | `10` | Maximum number of remote calls running at the same time; further calls are queued. |
| `fluxnova.a2a.agent-card.ttl` | `PT5M` | Time-to-live of cached agent cards. A zero or negative value means cards never expire. |
| `fluxnova.a2a.agent-card.refresh-interval` | `PT5M` | Delay between background refresh runs (fixed delay, so runs never overlap). Each run re-fetches expired cards and retries cards whose first fetch failed. Runs on the plugin's own thread; Spring scheduling is not enabled. |
| `fluxnova.a2a.agents.<agent-ref>.auth.type` | `none` | `bearer`, `api-key` or `none`. |
| `fluxnova.a2a.agents.<agent-ref>.auth.token` | | Bearer token. Required for `bearer`. Sent as `Authorization: Bearer <token>`. |
| `fluxnova.a2a.agents.<agent-ref>.auth.header-name` | | Header name. Required for `api-key`. |
| `fluxnova.a2a.agents.<agent-ref>.auth.header-value` | | Header value. Required for `api-key`. |

### Authentication

Authentication is static configuration only. The plugin does not fetch, refresh or cache tokens. Missing bearer tokens or API-key header settings are rejected at startup by `A2aAuthConfigValidator`.

The default provider fails closed: a task whose `agent-ref` has no `fluxnova.a2a.agents.<agent-ref>.auth` entry is not called, and fails with `a2a-auth-error` (no agent card is fetched for it either). To call an agent without authentication, configure `auth.type: none` for its `agent-ref`, or leave `agent-ref` out.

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

- Cards are only fetched in the background, never inside an engine transaction. Building the tool catalogue and each orchestration turn read the cache only.
- A card that is not cached yet is fetched as soon as it is first needed: at deployment for agent tools with a literal URL, and on the first orchestration turn that resolves an EL URL. Until it arrives, the tool is described from its BPMN name and documentation.
- Cards are cached per base URL for the configured TTL.
- A background scheduler (`fluxnova.a2a.agent-card.refresh-interval`) re-fetches expired cards.
- If a re-fetch fails, the last known good card is kept and served, so a short outage of the remote agent does not remove its skills.
- If the very first fetch for a URL fails, nothing is cached, but the URL is remembered and retried on every scheduler run until it succeeds.
- When a re-fetched card differs from the cached one, or a previously failed fetch succeeds, registered `AgentCardCache.AgentCardChangeListener`s are notified. The agentic modules use this to rebuild their tool catalogues so the LLM sees the new skills.

## Protocol and auth support

This module is a synchronous A2A v0.3.0 client for JSON-RPC `message/send`. It implements the subset below; it has not been certified against other A2A implementations.

### Request

| Aspect | Behaviour |
|---|---|
| Method | `message/send` (JSON-RPC 2.0, HTTP POST to the configured `url`) |
| Message | One `user` message with a single text part (the prompt), `kind: "message"` and a `messageId` |
| `messageId` | The activity instance id of the task: unique per call and the same for every send of that call, so the agent can recognise a repeated message |
| `configuration.blocking` | Always `true`: the agent is asked to answer only once the task is in a final or interrupted state |
| `contextId` / `taskId` | Not sent; every call starts a new conversation |

### Response

| Result | Outcome |
|---|---|
| `Message` (`kind: "message"`) | Success; its text parts are the response |
| `Task` in state `completed` | Success; artifact text, or the status message text if there is none |
| `failed`, `rejected`, `canceled` | `a2a-remote-call-error` with the agent's status message |
| `input-required` | `a2a-remote-call-error`: multi-turn conversations are not supported |
| `auth-required` | `a2a-auth-error` |
| `submitted`, `working` | `a2a-remote-call-error`: the task is still running and this client does not poll |
| `unknown`, any other state | `a2a-remote-call-error` |
| JSON-RPC `error` | `a2a-remote-call-error` with code and message |

### Not supported

- Streaming (`message/stream`), polling (`tasks/get`), resubscription and push notifications. A long-running task must complete within the read timeout (`fluxnova.a2a.timeout`).
- Multi-turn conversations (`input-required` follow-ups, `contextId` / `taskId` continuation).
- Non-text request parts (files, data) and non-text response parts, which are ignored.
- The gRPC and HTTP+JSON transports.
- Reading `securitySchemes` from the agent card; the authenticated extended agent card.

### Authentication support

| Supported | Not supported |
|---|---|
| Static `Authorization: Bearer <token>` per `agent-ref` | OAuth 2.0 token acquisition, refresh, audience checks and revocation |
| Static API-key header per `agent-ref` | mTLS client certificates (the plugin's HTTP client uses the JVM default TLS settings) |
| Startup validation of configured entries | Negotiating auth from the agent card's `securitySchemes` |
| Fail-closed for an unconfigured `agent-ref` | Built-in secrets-manager integration (credentials are Spring properties; use your secrets store's Spring property source) |
| Replaceable `A2aAuthProvider` bean for custom schemes | |

### Delivery

A call is sent at most once per activity instance: it is sent only after the starting transaction commits, and it is not retried. A call in flight when the application stops is lost and the task keeps waiting; a timer boundary event handles that case.

## Key Classes

| Class | Role |
|---|---|
| `A2aRemoteCallPlugin` | `ProcessEnginePlugin` that registers the task type, the parse listener and the completion job handler |
| `A2aRemoteCallParseListener` | Parses `<a2a-remote:config>`, attaches the behaviour and requests agent cards of agent tools |
| `A2aRemoteCallActivityBehaviour` | Wait-state behaviour: schedules the call, then stores the result or raises the error when signalled |
| `A2aRemoteCallExecutor` | Sends calls after commit on a bounded pool and records their outcome with a completion job |
| `A2aCallCompletionJobHandler` | Completes the waiting task with the call outcome |
| `A2aInvocationService` | Sends the JSON-RPC `message/send` request and parses the response |
| `A2aAuthProvider` | Supplies auth headers per `agent-ref` |
| `AgentCardCache` | TTL cache of remote agent cards with stale fallback, retry of failed first fetches and change notification |
| `AgentCardRefreshScheduler` | Background refresh and prefetch of agent cards on its own thread |
| `A2aToolEntryContributor` | Agentic extension point: describes `a2a-remote` tools to the LLM from the cached card |
| `A2aToolCatalogueEnricher` | Agentic extension point: per-turn description of tools with EL URLs |
| `A2aRemoteCallAutoConfiguration` | Spring Boot wiring |
| `A2aAgenticAutoConfiguration` | Spring Boot wiring of the agentic integration; active only with the agentic subprocess on the classpath |
