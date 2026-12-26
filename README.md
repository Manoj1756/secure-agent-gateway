# Secure Agent Gateway

A Spring Boot gateway that sits between AI agents and the tools they call,
enforcing **identity, per-tool RBAC, human approval for sensitive actions,
rate limiting, and audit logging** — so an agent never gets to act as a
super-user.

Built from scratch by Manoj B as an original project, drawing on his
background in IAM/RBAC and platform security. Concepts (MCP-style tool
calls, OAuth2, RBAC, audit) are industry patterns; all code here is his own.

## Why

When teams connect LLM agents to internal systems, the agent often ends up
holding a broad user session or a shared API key, and every tool call is
trusted. This gateway is the single governed choke point:

- **Who is calling?** A validated JWT identifies the user/agent and its
  roles/scopes (Keycloak in production).
- **May they call this tool?** Deny-by-default, per-tool RBAC. Tools a
  caller cannot use do not even appear in `tools/list`.
- **Is it sensitive?** Destructive tools need a human to approve each call
  before anything executes.
- **How often?** Per-caller + per-tool rate limiting — in-memory for a
  single instance, or Redis-backed so the limit is shared across replicas.
- **What happened?** Every decision is audited — caller, tool, decision,
  latency — with argument *values* never stored, only their SHA-256 hash.
  Entries are kept locally (`GET /audit`) and can also be streamed to
  Kafka for downstream consumers (SIEM, analytics, alerting).
- **Where did time go, and how often?** Every request is traced with
  OpenTelemetry (spans per pipeline stage, exported to Jaeger) and
  counted in Prometheus metrics by tool and decision. Audit entries
  carry the trace id, so audit, logs, and traces join up.

## Architecture

```mermaid
flowchart LR
    Agent["AI agent / MCP client"] -->|"POST /mcp (JSON-RPC)"| GW
    Human["Human approver"] -->|"GET/POST /approvals"| GW
    Auditor["Auditor"] -->|"GET /audit"| GW
    KC["Keycloak (OIDC)"] -.->|"JWT validation"| GW
    REDIS["Redis (optional)"] -.->|"shared rate-limit counters"| RL
    subgraph GW["Secure Agent Gateway (Spring Boot)"]
        ID["Identity resolution"] --> RL["Rate limiter"]
        RL --> POL["Policy engine<br/>(deny-by-default RBAC)"]
        POL -->|"normal tool"| EXEC["Tool execution"]
        POL -->|"sensitive tool"| APPR["Approval queue"]
        APPR -->|"human approves"| EXEC
        POL --> AUD["Audit log"]
        EXEC --> AUD
    end
    EXEC --> Tools["Tools<br/>(demo: ping, echo, delete_record)"]
    AUD -.->|"audit events (optional)"| KAFKA["Kafka topic<br/>gateway.audit.events"]
    GW -.->|"OTLP spans"| JAEGER["Jaeger<br/>(trace UI :16686)"]
    PROM["Prometheus"] -.->|"scrape /actuator/prometheus"| GW
```

Request flow for `tools/call`: identity → tool lookup → rate limit →
policy (allow / deny / approval-required) → execute or queue for approval →
audit. Every outcome, including denials, is recorded.

## Tech stack

Java 17 · Spring Boot 3.3 · Spring Security OAuth2 resource server ·
Keycloak · Redis (optional, distributed rate limiting) · Kafka
(optional, audit streaming) · Micrometer + OpenTelemetry (tracing to
Jaeger, Prometheus metrics) · Docker.
No exotic dependencies.

## Run it

### Option A: demo mode (fastest, local only)

Demo mode reads identity from `X-Demo-*` headers so you can try everything
with curl before wiring up Keycloak.

> ⚠️ **Never enable demo mode in production.** Anyone can set those
> headers. It exists purely for local development and tests.

```bash
mvn spring-boot:run -Dspring-boot.run.arguments=--gateway.demo-mode=true
```

### Option B: Keycloak mode (real JWT auth)

Simplest local setup: Keycloak in Docker, gateway on your machine, so the
token issuer (`http://localhost:8081/realms/agent-gateway`) matches on
both sides:

```bash
docker compose up keycloak redis
SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI=http://localhost:8081/realms/agent-gateway \
  mvn spring-boot:run
```

(`docker compose up --build` also runs the gateway in Docker; then set
Keycloak's `KC_HOSTNAME` so issued tokens carry an `iss` claim matching
the gateway's configured issuer URI, or JWT validation will reject them.)

Then in the Keycloak admin console (http://localhost:8081, `admin`/`admin`):

1. Create realm `agent-gateway`.
2. Create realm roles: `agent-user`, `agent-admin`, `approver`, `auditor`.
3. Create a client (e.g. `agent-client`, client authentication on,
   service accounts enabled) and assign it the roles you want to test.
4. Get a token and call the gateway with it:

```bash
TOKEN=$(curl -s -X POST \
  http://localhost:8081/realms/agent-gateway/protocol/openid-connect/token \
  -d grant_type=client_credentials \
  -d client_id=agent-client -d client_secret=<your-secret> \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')

curl -s -X POST http://localhost:8080/mcp \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

Without Docker: set `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI` to your realm URL and run
`mvn spring-boot:run`. With neither demo mode nor an issuer configured,
the app refuses to start — secure by default.

### Redis rate limiting (multi-replica)

By default the rate limiter is in-memory: correct for one gateway
instance, and demo mode/tests need no Redis. When running more than one
replica, switch the store to Redis so every replica counts against the
same per-caller+tool budget:

```bash
docker compose up redis
GATEWAY_RATE_LIMIT_STORE=redis \
SPRING_DATA_REDIS_HOST=localhost SPRING_DATA_REDIS_PORT=6379 \
GATEWAY_REDIS_HEALTH_ENABLED=true \
  mvn spring-boot:run -Dspring-boot.run.arguments=--gateway.demo-mode=true
```

In Docker Compose the gateway already defaults to the Redis store
against the bundled `redis` service (override with
`GATEWAY_RATE_LIMIT_STORE=memory`). Keys look like
`gateway:ratelimit:<caller>:<tool>` and expire with the window; check
them with `redis-cli --scan --pattern 'gateway:ratelimit:*'`.

**If Redis goes down:** the default is *fail closed* — tool calls are
denied and the failure is logged at ERROR. For a security gateway that
is the safer default: knocking out Redis must not remove throttling
from sensitive tools. The cost is availability, since a Redis outage
then blocks tool calls. Set `GATEWAY_RATE_LIMIT_FAIL_OPEN=true` to fail
open instead (calls allowed unthrottled; identity, RBAC and human
approval are still enforced either way).

### Kafka audit streaming

Audit entries are always recorded locally and served by `GET /audit`.
Optionally, each entry is also published as a JSON event to Kafka, so a
SIEM, analytics pipeline, or alerting consumer can subscribe without
polling the gateway. Streaming is **off by default** — with it disabled
there are no Kafka beans and no broker connection, so demo mode and
tests need no Kafka.

In Docker Compose it is on by default against the bundled single-node
KRaft `kafka` service:

```bash
GATEWAY_DEMO_MODE=true docker compose up --build gateway redis kafka
# opt out: GATEWAY_AUDIT_KAFKA_ENABLED=false docker compose up --build gateway redis
```

Or against your own broker:

```bash
GATEWAY_AUDIT_KAFKA_ENABLED=true \
SPRING_KAFKA_BOOTSTRAP_SERVERS=localhost:9092 \
  mvn spring-boot:run -Dspring-boot.run.arguments=--gateway.demo-mode=true
```

Events go to topic `gateway.audit.events` (configurable), keyed by
caller id so one caller's events stay ordered on a partition. Argument
values are never published, only their hash — same rule as the local
log. Example event:

```json
{"eventId":"3f6b0f5e-...","timestamp":"2026-12-26T05:00:00Z",
 "caller":"alice","method":"tools/call","tool":"delete_record",
 "decision":"DENY","detail":"missing role agent-admin",
 "argumentsHash":"abc123...","latencyMillis":7,
 "traceId":"4bf92f3577b34da6a3ce929d0e0e4736","spanId":"00f067aa0ba902b7"}
```

Consume them (host-side listener is on port 9094 in Compose):

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 \
  --topic gateway.audit.events --from-beginning
```

**Semantics, honestly:** delivery is at-least-once and best-effort.
The entry is recorded locally first, then sent asynchronously with
`acks=all` and producer idempotence enabled, so broker-acked events
are not lost to a single broker failure and producer retries do not
duplicate within a session. But a gateway crash between the local
record and the broker ack can lose the streamed copy, and duplicates
are possible across restarts — consumers should deduplicate on
`eventId`. A hard guarantee (every decision in Kafka exactly once)
would need a transactional outbox: write the audit row and an outbox
row in one database transaction, then relay to Kafka. That is the
production upgrade path; this gateway deliberately keeps the local
record as the source of truth.

**If Kafka goes down:** by default publish failures are logged at
ERROR and swallowed — tool calls are unaffected and the local audit
entry is retained. Set `GATEWAY_AUDIT_KAFKA_FAIL_ON_ERROR=true` for
strict mode: the send is awaited (up to 10s) and failures surface as
errors. Note the tool call has usually already executed by audit
time, so strict mode buys visibility, not prevention.

### Observability (OpenTelemetry tracing + Prometheus metrics)

Every request is instrumented with Micrometer Observations exported as
OpenTelemetry spans over OTLP (library instrumentation, no Java agent).
Inbound W3C `traceparent` headers are honoured, so a caller's trace
continues through the gateway. Span tree for a tool call:

```
http post /mcp                     (Spring Boot server span)
└── mcp.tools.call                 tags: mcp.method, caller.id,
    │                              tool.name, tool.sensitivity,
    │                              gateway.decision
    ├── gateway.rate_limit.check   tag: gateway.outcome
    ├── gateway.policy.decision    tag: gateway.decision
    ├── gateway.approval.create    (sensitive tools only)
    ├── gateway.tool.execute       (allowed calls only)
    └── gateway.audit.publish      (Kafka streaming only)
```

`tools/list` gets an `mcp.tools.list` span; approvals get
`gateway.approval.approve` / `gateway.approval.reject` spans (a
separate trace from the original call — a human acts later; the
approval id in both audit entries links them).

**See traces in Jaeger** (Compose includes Jaeger all-in-one):

```bash
GATEWAY_DEMO_MODE=true docker compose up --build gateway redis kafka jaeger
# make a few /mcp calls (see "Try the flows"), then open
# http://localhost:16686 and search service "secure-agent-gateway"
```

Opt out by simply not starting `jaeger`: span export is asynchronous
and best-effort, so with no collector the gateway starts and serves
normally and spans are dropped after a logged export failure. Point
`MANAGEMENT_OTLP_TRACING_ENDPOINT` at any OTLP/HTTP collector to use
your own. Sampling defaults to 1.0 (trace everything) for demo/local;
lower `MANAGEMENT_TRACING_SAMPLING_PROBABILITY` in production (e.g.
`0.1`) — audit entries keep their trace ids either way, but unsampled
traces won't be in Jaeger.

**Audit ↔ trace ↔ log correlation:** each audit entry (local and
Kafka) carries `traceId`/`spanId` of the call span, and log lines are
prefixed with `[traceId,spanId]`. From a Kafka audit event or an
`/audit` entry you can jump straight to the Jaeger trace, and grep
logs by the same ids.

**Metrics** (Micrometer, scrape `/actuator/prometheus`, or browse
`/actuator/metrics`; both require authentication outside demo mode):

| Metric | Tags | Meaning |
|---|---|---|
| `gateway_tool_calls_total` | `tool`, `decision` | Tool-call outcomes |
| `gateway_tool_call_duration_seconds` | `tool`, `decision` | End-to-end call latency |
| `gateway_rate_limit_rejections_total` | `tool` | Rate-limit rejections |
| `gateway_approvals_total` | `outcome`, `tool` | requested/approved/rejected/conflict/forbidden |
| `gateway_tools_list_total`, `gateway_tools_visible` | — | tools/list calls, visible-tool count |

**Privacy and cardinality:** argument values and tokens are never
tagged on spans or metrics. Caller id is a span tag only (already in
the audit log), never a metric tag. Metric tags are bounded sets
(tool, decision/outcome); unknown tool names from callers are
bucketed as `tool="unknown"` in metrics so callers can't inflate
cardinality. A policy denial or rate-limit rejection is tagged as a
`gateway.decision` outcome, **not** a span error — error status is
reserved for execution/system failures, keeping error-rate alerts
meaningful.

### Tests

```bash
mvn test
```

Covers the policy engine (allow/deny/approval, deny-by-default), the
approval lifecycle, both rate limiters (in-memory window reset; Redis
allow/deny, key format, and fail-open/fail-closed behaviour with a
mocked Redis template, so no Redis server is needed), Kafka audit
publishing (topic/key/JSON payload including trace ids, no argument
values, default vs strict failure behaviour with a mocked
KafkaTemplate, and no Kafka beans at all when streaming is disabled),
observability (allowed/denied span trees and tags via an in-memory
span exporter — no collector needed — metric increments, and
audit-entry trace correlation; metric tag cardinality rules), and
MockMvc end-to-end tests for role-filtered `tools/list` and the
allowed/denied/approval-required call flows.

## Try the flows (demo mode)

**List tools as a normal agent** — sees `ping` only; `echo` needs a scope
and `delete_record` needs the admin role, so neither is even listed:

```bash
curl -s -X POST http://localhost:8080/mcp \
  -H 'Content-Type: application/json' \
  -H 'X-Demo-User: alice' -H 'X-Demo-Roles: agent-user' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

**Allowed call:**

```bash
curl -s -X POST http://localhost:8080/mcp \
  -H 'Content-Type: application/json' \
  -H 'X-Demo-User: alice' -H 'X-Demo-Roles: agent-user' \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/call",
       "params":{"name":"ping","arguments":{}}}'
# -> {"jsonrpc":"2.0","id":2,"result":{"status":"ok","tool":"ping",
#     "output":{"pong":true,"serverTime":"..."}}}
```

**Denied call** — `agent-user` may not delete records:

```bash
curl -s -X POST http://localhost:8080/mcp \
  -H 'Content-Type: application/json' \
  -H 'X-Demo-User: mallory' -H 'X-Demo-Roles: agent-user' \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call",
       "params":{"name":"delete_record","arguments":{"recordId":"42"}}}'
# -> error -32001, data.decision = "DENY"
```

**Sensitive call → human approval.** An admin agent requests the delete;
nothing executes yet:

```bash
curl -s -X POST http://localhost:8080/mcp \
  -H 'Content-Type: application/json' \
  -H 'X-Demo-User: admin-agent' -H 'X-Demo-Roles: agent-admin' \
  -d '{"jsonrpc":"2.0","id":4,"method":"tools/call",
       "params":{"name":"delete_record","arguments":{"recordId":"42"}}}'
# -> result.status = "approval_required", result.approvalId = "<uuid>"
```

A human approver reviews and approves (use the returned approval id):

```bash
curl -s http://localhost:8080/approvals \
  -H 'X-Demo-User: priya' -H 'X-Demo-Roles: approver'

curl -s -X POST http://localhost:8080/approvals/<approvalId>/approve \
  -H 'X-Demo-User: priya' -H 'X-Demo-Roles: approver'
# -> {"status":"approved_and_executed", ... "output":{"deleted":true,...}}
```

Reject with `POST /approvals/<approvalId>/reject` instead. Approvals
expire after 15 minutes (configurable) and can be decided only once.

**Audit trail** (approver or auditor role):

```bash
curl -s 'http://localhost:8080/audit?limit=20' \
  -H 'X-Demo-User: priya' -H 'X-Demo-Roles: auditor'
```

## Demo tools

| Tool | Requires | Sensitivity | Notes |
|---|---|---|---|
| `ping` | role `agent-user` | normal | Health check |
| `echo` | scope `tools:echo` | normal | Echoes a message |
| `delete_record` | role `agent-admin` | **sensitive** | Simulated delete; needs approval |

Add real tools by implementing `GatewayTool` and registering the bean —
the gateway enforces its declared roles/scopes/sensitivity automatically.

## Design decisions

- **Deny by default.** A tool with no matching role/scope for the caller is
  denied, and hidden from `tools/list`. A tool declaring no requirements
  is callable by nobody.
- **Approval is per call, not per tool.** Even an authorised admin agent
  cannot run a sensitive tool until a human approves that specific call.
  Approvals expire and are single-decision (race-safe via atomic replace).
- **Audit without leakage.** Argument values are never logged or shown to
  approvers; only a SHA-256 hash of their canonical JSON is stored.
- **Atomic rate-limit counting.** The Redis limiter increments and sets
  the window expiry in one Lua script (`INCR` + `PEXPIRE`). Two separate
  client calls would race: a crash or interleaving between them could
  leave a key with no TTL, limiting that caller forever. Fixed windows
  are simple and predictable; the known trade-off is a possible 2x burst
  across a window boundary, acceptable here — a sliding window or token
  bucket is the upgrade if that ever matters.
- **Fail closed by default.** If Redis is unreachable, calls are denied
  (configurable to fail open). See "Redis rate limiting" above for the
  security-vs-availability trade-off.
- **Interfaces at the seams.** `RateLimiter` has in-memory and Redis
  implementations selected by one property; `AuditPublisher` is the
  seam for streaming audit entries (Kafka implementation included,
  off by default). Remaining in-memory stores sit behind small
  interfaces/records so a database can replace them without touching
  the request path.
- **Audit streaming is best-effort, local record is truth.** Kafka
  publishing is asynchronous, at-least-once, keyed by caller, and
  failure-isolated by default. Exactly-once audit delivery would need
  a transactional outbox — documented rather than pretended. See
  "Kafka audit streaming" above.
- **Pure policy logic.** `PolicyEngine` has no I/O, so authorization rules
  are exhaustively unit-tested and could later move to OPA/Cedar.
- **Secure default, explicit demo.** Production mode requires a JWT issuer;
  demo header auth is opt-in, loudly documented, and off by default.
- **Denial is an outcome, not an error.** Traces tag policy/rate-limit
  decisions as `gateway.decision`; span error status is only for
  execution/system failures, so dashboards can alert on real breakage
  without paging on every correctly-denied agent call. Metrics use
  bounded tags only (tool/decision), never caller, and unknown tool
  names are bucketed to stop cardinality abuse. Audit entries carry
  trace ids, joining audit, logs, and Jaeger traces.

## Configuration

| Property / env | Default | Meaning |
|---|---|---|
| `gateway.demo-mode` / `GATEWAY_DEMO_MODE` | `false` | Header identity, no JWT. Local only |
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI` | — | Keycloak realm URL (required unless demo) |
| `gateway.rate-limit.capacity` | `30` | Calls per caller+tool per window |
| `gateway.rate-limit.window-seconds` | `60` | Rate-limit window |
| `gateway.rate-limit.store` / `GATEWAY_RATE_LIMIT_STORE` | `memory` | `memory` (per-instance) or `redis` (shared across replicas) |
| `gateway.rate-limit.key-prefix` | `gateway:ratelimit:` | Redis key prefix (redis store) |
| `gateway.rate-limit.fail-open` / `GATEWAY_RATE_LIMIT_FAIL_OPEN` | `false` | Redis down: `false` denies calls (fail closed), `true` allows unthrottled |
| `SPRING_DATA_REDIS_HOST` / `_PORT` / `_PASSWORD` | `localhost` / `6379` / — | Redis connection (redis store) |
| `GATEWAY_REDIS_HEALTH_ENABLED` | `false` | Include Redis in `/actuator/health` (enable with redis store) |
| `gateway.approval.ttl-minutes` | `15` | Approval expiry |
| `gateway.audit.max-entries` | `500` | In-memory audit ring size |
| `gateway.audit.kafka.enabled` / `GATEWAY_AUDIT_KAFKA_ENABLED` | `false` | Stream audit events to Kafka (on by default in Compose) |
| `gateway.audit.kafka.topic` / `GATEWAY_AUDIT_KAFKA_TOPIC` | `gateway.audit.events` | Audit event topic, keyed by caller |
| `gateway.audit.kafka.fail-on-error` / `GATEWAY_AUDIT_KAFKA_FAIL_ON_ERROR` | `false` | Strict mode: await publish, surface failures |
| `SPRING_KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka brokers (streaming only) |
| `MANAGEMENT_TRACING_SAMPLING_PROBABILITY` | `1.0` | Trace sampling (lower in production, e.g. `0.1`) |
| `MANAGEMENT_OTLP_TRACING_ENDPOINT` | `http://localhost:4318/v1/traces` | OTLP/HTTP collector (Jaeger in Compose); export is best-effort |

## Roadmap

- Redis-backed approval store (rate limiting is already Redis-backed)
- Persistent audit storage + transactional outbox for exactly-once
  Kafka audit delivery (streaming itself is implemented, best-effort)
- Per-tool latency dashboards/alerts on the Prometheus metrics
  (tracing + metrics themselves are implemented)
- Kubernetes manifests / Helm chart
- Policy-as-code (OPA or Cedar) behind the `PolicyEngine` API
- Token exchange: down-scope a user's token before handing it to an agent
- Real tool integrations and an agent evaluation harness
  (allowed tasks succeed, forbidden tasks are blocked)

## What I built (résumé / interview summary)

> Designed and built **Secure Agent Gateway**, a Spring Boot gateway
> governing AI-agent tool calls: OAuth2/JWT identity via Keycloak,
> deny-by-default per-tool RBAC with role-filtered tool discovery,
> human-approval workflow for sensitive actions, per-caller rate
> limiting (in-memory or Redis-backed with atomic Lua counting, shared
> across replicas, fail-closed by default), and a privacy-preserving
> audit trail (argument hashing) with optional Kafka event streaming
> (at-least-once, keyed by caller, failure-isolated by default).
> OpenTelemetry tracing per pipeline stage (Micrometer Observation +
> OTLP to Jaeger, W3C trace-context propagation, audit↔trace
> correlation) and Prometheus metrics by tool/decision with bounded
> cardinality. Covered by unit and MockMvc integration tests;
> containerised with Docker Compose (gateway + Keycloak + Redis +
> Kafka + Jaeger).

Talking points: why agents must not inherit broad user sessions; why
approval is per call; how deny-by-default + hidden tools reduce attack
surface; why the Redis increment+expiry must be one atomic Lua script;
fail-open vs fail-closed when Redis dies; fixed-window burst trade-offs;
how the remaining in-memory stores evolve to a database at scale;
at-least-once vs exactly-once audit delivery and the transactional
outbox; what the audit hash does and does not prove; why denials are
span outcomes rather than span errors; metric cardinality and why
caller id is a span tag but never a metric tag; sampling trade-offs.
