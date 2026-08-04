# Implementation Plan: Initial MCP Server

**Branch**: `002-initial-mcp-server` | **Date**: 2026-03-19 | **Spec**: [spec.md](spec.md)
**Input**: Feature specification from `/specs/002-initial-mcp-server/spec.md`

## Summary

Build the initial version of a Java MCP server using Micronaut Framework that exposes a single HTTP `POST /rpc` endpoint accepting JSON-RPC 2.0 payloads. The server decodes a base64-encoded SQL query, fetches JDBC credentials from HashiCorp Vault (static token auth, with retry), executes the query, and returns results as a JSON array. Credentials are cleared from memory immediately after use. The application ships with a Docker Compose setup that includes a Vault dev instance.

## Technical Context

**Language/Version**: Java 25
**Primary Dependencies**: Micronaut 4.8.0 (HTTP server Netty, HTTP client, serde-jackson, retry), Logback/SLF4J, TestContainers 1.20.1, MockServer 5.15.0
**Storage**: No persistent storage — JDBC connections created on-demand per request using credentials from Vault
**Testing**: Micronaut Test + JUnit 5 + TestContainers (PostgreSQL) + MockServer (Vault simulation). Integration tests only — no unit tests (constitution NON-NEGOTIABLE).
**Target Platform**: Linux server (Docker container), Java 25 JRE
**Project Type**: Web service (single HTTP endpoint)
**Performance Goals**: Complete query cycle within 5 minutes for result sets up to 1000 rows
**Constraints**: Credentials must be cleared from memory after connection setup; no connection pooling; max 1000 rows per query response
**Scale/Scope**: Single-instance service; single endpoint; single JSON-RPC method (`query`)

## Constitution Check

| Principle | Status | Notes |
|-----------|--------|-------|
| Integration tests only (NO unit tests) | PASS | All tests use `@MicronautTest` + TestContainers + MockServer |
| External resources mocked via container/mock server | PASS | PostgreSQL via TestContainers; Vault via MockServer container |
| No credentials held in memory after connection | PASS | `DatabaseCredentials` fields nulled in `finally` block |
| Feature in own branch + PR | PASS | Branch `002-initial-mcp-server` already created |

**Constitution Check: PASS** — No violations. No complexity tracking needed.

## Project Structure

### Documentation (this feature)

```text
specs/002-initial-mcp-server/
├── plan.md              # This file
├── research.md          # Phase 0 output
├── data-model.md        # Phase 1 output
├── quickstart.md        # Phase 1 output
├── contracts/
│   └── json-rpc-api.md  # JSON-RPC API contract
├── checklists/
│   └── requirements.md
└── tasks.md             # Phase 2 output (/speckit.tasks)
```

### Source Code (repository root)

```text
src/
├── main/
│   ├── java/
│   │   └── com/example/mcp/
│   │       ├── Application.java
│   │       ├── controller/
│   │       │   └── RpcController.java
│   │       ├── service/
│   │       │   ├── QueryService.java
│   │       │   └── VaultService.java
│   │       ├── model/
│   │       │   ├── JsonRpcRequest.java
│   │       │   ├── JsonRpcResponse.java
│   │       │   ├── JsonRpcError.java
│   │       │   ├── QueryParams.java
│   │       │   └── DatabaseCredentials.java
│   │       └── config/
│   │           └── VaultConfig.java
│   └── resources/
│       ├── application.yml
│       └── logback.xml
└── test/
    ├── java/
    │   └── com/example/mcp/
    │       ├── QueryExecutionTest.java
    │       ├── CredentialSecurityTest.java
    │       └── ErrorHandlingTest.java
    └── resources/
        └── application-test.yml

docker/
└── vault-init.sh

docker-compose.yml
Dockerfile
pom.xml
```

**Structure Decision**: Single Maven project. No multi-module setup needed — the application is a single HTTP service with no shared libraries. Test sources mirror main package structure for discoverability.

## Phase 0: Research

Research complete. See [research.md](research.md) for all decisions.

**Key resolved decisions**:
- JSON-RPC: plain Micronaut `@Controller` + `@Post` — no external JSON-RPC library
- Vault client: Micronaut declarative `@Client` calling Vault KV v2 REST API directly
- Vault retry: Micronaut `@Retryable` (3 attempts, exponential backoff, 500ms initial delay)
- JDBC: `DriverManager.getConnection()` per request — no DataSource bean (dynamic credentials)
- Testing: `@MicronautTest` + `PostgreSQLContainer` + `MockServerContainer`
- Build: Maven + Micronaut 4.8.0 parent BOM, Java 25

## Phase 1: Design & Contracts

### Data Model

See [data-model.md](data-model.md).

**Entities**:
- `JsonRpcRequest` — incoming request (jsonrpc, method, params, id)
- `QueryParams` — params for `method="query"` (base64 query, credentials_name)
- `DatabaseCredentials` — transient Vault-sourced credentials (url, username, password); cleared after use
- `JsonRpcResponse` — success (result array) or error (code + message)
- `QueryResultRow` — `Map<String, Object>`, binary columns excluded, nulls as JSON null

### API Contract

See [contracts/json-rpc-api.md](contracts/json-rpc-api.md).

**Single endpoint**: `POST /rpc`
**Single method**: `query`
**Error codes**: -32700 (parse), -32600 (invalid request), -32601 (method not found), -32602 (invalid params), -32603 (internal error)

### Application Configuration

**`application.yml`** key settings:
```yaml
micronaut:
  application:
    name: generic-query-mcp-server
  server:
    port: 8080
    read-timeout: 5m

vault:
  uri: ${VAULT_ADDR:http://localhost:8200}
  token: ${VAULT_TOKEN}
  secret-path: ${VAULT_SECRET_PATH:secret}
```

**`application-test.yml`** overrides Vault URI and disables real network calls (MockServer URL injected per test).

### Docker Compose

Two services:
1. **`vault`** (`hashicorp/vault:1.15`) — dev mode with known root token; init script seeds `secret/data/sample-db`
2. **`app`** — Micronaut app built via multi-stage Dockerfile; depends on `vault`; receives `VAULT_ADDR` and `VAULT_TOKEN` via environment

### Key Implementation Notes

1. **Credential clearing**: `DatabaseCredentials` fields are set to `null` inside a `finally` block wrapping `DriverManager.getConnection()`. This ensures clearing happens regardless of connection success or failure.

2. **LIMIT detection**: Regex `(?i)\bLIMIT\s+\d+` applied to the decoded query string. If no match, append ` LIMIT 1000`.

3. **Binary column filtering**: After `rs.getMetaData()`, check `getColumnType(i)` against `Types.BLOB`, `Types.BINARY`, `Types.VARBINARY`, `Types.LONGVARBINARY`. Skip those columns when building the row map.

4. **Vault retry scope**: `@Retryable` applies only to the Vault HTTP call. `HttpClientResponseException` with status 404 or 403 is excluded from retry (via `excludes` on the annotation or manual check). Only network exceptions and 5xx responses trigger retry.

5. **Logging discipline**: Query text is never logged. Credentials are never logged. Log: request received (method + id), Vault lookup start/success/failure, connection established/failed, query executed (row count), errors with stack traces.

6. **JSON-RPC `id` pass-through**: The `id` field from the request is echoed to the response. If the request cannot be parsed at all, `id` is `null` in the error response.
