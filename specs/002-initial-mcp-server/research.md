# Research: Initial MCP Server Implementation

**Phase**: 0 | **Date**: 2026-03-19 | **Branch**: `002-initial-mcp-server`

---

## Decision 1: JSON-RPC 2.0 Endpoint Implementation

**Decision**: Implement as a plain Micronaut HTTP POST controller. No external JSON-RPC library needed.

**Rationale**: Micronaut has no native JSON-RPC module. A single `@Controller` with `@Post` accepting a `@Body JsonRpcRequest` DTO is idiomatic, lightweight, and fully testable. The `method` field in the request is inspected to dispatch to the appropriate handler.

**Alternatives considered**:
- Third-party `micronaut-json-rpc` wrappers — immature/unavailable for Micronaut 4.x
- One controller per JSON-RPC method — violates JSON-RPC spec (single endpoint)

**Key implementation notes**:
- Single endpoint: `POST /rpc`
- Request DTO fields: `jsonrpc` (String), `method` (String), `params` (JsonNode), `id` (Object)
- Dispatch on `method` field via switch/map
- For `method="query"`, deserialize `params` into `QueryParams` DTO (`query`, `credentials_name`)
- Error responses use standard JSON-RPC 2.0 error codes:
  - `-32600`: Invalid Request (malformed payload, empty query)
  - `-32602`: Invalid params (missing `credentials_name`)
  - `-32603`: Internal error (Vault failure, DB failure)

---

## Decision 2: Vault Client Approach

**Decision**: Use Micronaut's declarative HTTP client (`@Client`) to call HashiCorp Vault's REST API directly. No external Vault SDK dependency.

**Rationale**: Micronaut's `@Client` interface is idiomatic, testable via MockServer, and stays within the framework's ecosystem. Static token auth only requires an `X-Vault-Token` header — no complex auth flow.

**Alternatives considered**:
- BetterCloud `vault-java-driver` — adds external dependency; overkill for static token + KV reads
- `micronaut-config-vault` — designed for config bootstrapping at startup, not per-request runtime lookups

**Vault API used**:
- KV v2: `GET /v1/secret/data/{credentials_name}`
- Request header: `X-Vault-Token: <token>`
- Response structure:
  ```json
  {
    "data": {
      "data": {
        "url": "jdbc:postgresql://host:5432/db",
        "username": "dbuser",
        "password": "dbpass"
      }
    }
  }
  ```
- 404 → credentials not found → JSON-RPC error
- 403 → invalid token → JSON-RPC error

**Vault configuration** (in `application.yml`):
```yaml
vault:
  uri: ${VAULT_ADDR:http://localhost:8200}
  token: ${VAULT_TOKEN:dev-only-token}
  secret-path: ${VAULT_SECRET_PATH:secret}
```

---

## Decision 3: Vault Retry Strategy

**Decision**: Use Micronaut's `@Retryable` annotation from the `micronaut-retry` module with exponential delay (3 attempts, multiplier 2, initial delay 500ms).

**Rationale**: Native Micronaut retry is declarative and integrates with the DI container. Exponential backoff avoids thundering-herd on transient Vault failures. Max 3 retries means max ~3.5s added latency before failing, well within the 5-minute timeout.

**Alternatives considered**:
- Resilience4j — external dependency; heavier than needed
- Manual retry loop — boilerplate; not idiomatic Micronaut

**Retry applies to**: Vault HTTP calls only (network/5xx errors). 404 (not found) and 403 (forbidden) are NOT retried — they are deterministic failures.

---

## Decision 4: JDBC Execution

**Decision**: Use `java.sql.DriverManager.getConnection(url, username, password)` directly. No DataSource bean or connection pool.

**Rationale**: Credentials are dynamic (fetched from Vault per-request), so a pre-configured DataSource is not applicable. `DriverManager` is appropriate for on-demand connection creation. Connection pooling is explicitly out of scope (see spec Assumptions).

**Alternatives considered**:
- Micronaut DataSource — requires static config at startup; incompatible with per-request credentials
- HikariCP pool per credentials_name — premature optimization; out of scope

**LIMIT injection**: Case-insensitive regex `(?i)\bLIMIT\s+\d+` detects existing LIMIT. If absent, append ` LIMIT 1000` to the query string.

**ResultSet → JSON mapping**:
1. Read `ResultSetMetaData` for column names and types
2. For each row: iterate columns, skip binary types (`BLOB`, `BINARY`, `VARBINARY`, `LONGVARBINARY`, `Types.BLOB`, `Types.BINARY`, `Types.VARBINARY`, `Types.LONGVARBINARY`)
3. Map null values to JSON `null`; primitives to their JSON equivalents
4. Accumulate rows as `List<Map<String, Object>>` and serialize via Jackson

**Credential clearance**: After `DriverManager.getConnection()` returns (success or exception), null all fields on the credentials object in a `finally` block.

---

## Decision 5: Testing Strategy

**Decision**: Integration tests only using TestContainers (PostgreSQL) + MockServer (Vault). No unit tests per constitution.

**Rationale**: Matches the constitution's NON-NEGOTIABLE requirement: integration tests that mock only external resources with mock servers or containerized equivalents.

**Test setup**:
- `@MicronautTest` on test classes
- `PostgreSQLContainer` (TestContainers) for the real database
- `MockServerContainer` (TestContainers) for Vault HTTP API simulation
- Override `VAULT_ADDR` and database JDBC URL via Micronaut test property overrides

**Vault endpoints to mock**:
- `GET /v1/secret/data/{credentials_name}` → happy path (returns credentials)
- `GET /v1/secret/data/{credentials_name}` → 404 (credentials not found)
- `GET /v1/secret/data/{credentials_name}` → 500 × 3 (retry exhaustion test)

**Key Maven test dependencies**:
```xml
<dependency>
    <groupId>io.micronaut.test</groupId>
    <artifactId>micronaut-test-junit5</artifactId>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>org.testcontainers</groupId>
    <artifactId>testcontainers-bom</artifactId>
    <version>1.20.1</version>
    <type>pom</type>
    <scope>import</scope>
</dependency>
<dependency>
    <groupId>org.testcontainers</groupId>
    <artifactId>postgresql</artifactId>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>org.testcontainers</groupId>
    <artifactId>mockserver</artifactId>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>org.mock-server</groupId>
    <artifactId>mockserver-client-java</artifactId>
    <version>5.15.0</version>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>org.postgresql</groupId>
    <artifactId>postgresql</artifactId>
    <version>42.7.1</version>
    <scope>test</scope>
</dependency>
```

---

## Decision 6: Project Build — Maven + Micronaut 4.x

**Decision**: Maven with Micronaut parent BOM, Java 25, Netty HTTP server.

**Rationale**: Java 25 is the LTS release (September 2025) explicitly requested for this project. Micronaut 4.8.0 is the minimum version expected to ship with full Java 25 support. Maven is conventional for Java enterprise projects. Netty is the default and best-supported Micronaut server runtime.

**Key Maven dependencies** (compile scope unless noted):
```xml
<!-- Micronaut BOM parent -->
<parent>
  <groupId>io.micronaut</groupId>
  <artifactId>micronaut-parent</artifactId>
  <version>4.8.0</version>
</parent>

<!-- HTTP server -->
io.micronaut:micronaut-http-server-netty

<!-- HTTP client (for Vault calls) -->
io.micronaut:micronaut-http-client

<!-- Serialization -->
io.micronaut.serde:micronaut-serde-jackson

<!-- Retry -->
io.micronaut:micronaut-retry

<!-- Logging -->
ch.qos.logback:logback-classic
org.yaml:snakeyaml (for YAML config support)
```

**Annotation processor** (required for Micronaut DI):
```xml
io.micronaut:micronaut-inject-java
io.micronaut.serde:micronaut-serde-processor
```

---

## Decision 7: Docker Compose Setup

**Decision**: Two-service Docker Compose — Vault (dev mode) + Micronaut app. Vault pre-seeded with a sample secret via an init script.

**Rationale**: User explicitly requested Docker Compose with Vault. Dev mode Vault is appropriate for local development — no TLS, known root token, in-memory storage.

**Services**:
- `vault`: `hashicorp/vault:1.15` in dev mode, KV v2 engine enabled, sample secret seeded
- `app`: Micronaut application built via multi-stage Dockerfile

**Vault initialization**: A shell script (`docker/vault-init.sh`) runs after Vault starts to enable the KV v2 secrets engine and seed a sample secret for local development.

**Vault dev mode environment variables**:
- `VAULT_DEV_ROOT_TOKEN_ID=dev-root-token` (known token for local dev)
- `VAULT_DEV_LISTEN_ADDRESS=0.0.0.0:8200`

**App environment variables** (passed via Docker Compose `environment`):
- `VAULT_ADDR=http://vault:8200`
- `VAULT_TOKEN=dev-root-token`
