# Tasks: Initial MCP Server Implementation

**Input**: Design documents from `/specs/002-initial-mcp-server/`
**Prerequisites**: plan.md ✓, spec.md ✓, research.md ✓, data-model.md ✓, contracts/ ✓

**Tests**: Integration tests are REQUIRED (constitution non-negotiable). No unit tests.

**Organization**: Tasks are grouped by user story to enable independent implementation and testing of each story.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: Can run in parallel (different files, no dependencies on incomplete tasks)
- **[Story]**: Which user story this task belongs to (US1, US2, US3)
- All paths are relative to repository root

---

## Phase 1: Setup (Shared Infrastructure)

**Purpose**: Create Maven project skeleton, configuration files, and Docker infrastructure

- [X] T001 Create pom.xml at repository root with Micronaut 4.8.0 BOM parent, Java 25 source/target, micronaut-http-server-netty, micronaut-http-client, micronaut-serde-jackson, micronaut-retry, logback-classic, snakeyaml (main); micronaut-test-junit5, junit-jupiter, testcontainers BOM 1.20.1, testcontainers:postgresql, testcontainers:mockserver, mockserver-client-java:5.15.0, postgresql:42.7.1 (test); micronaut-inject-java + micronaut-serde-processor annotation processors
- [X] T002 [P] Create src/main/resources/application.yml with micronaut.application.name=generic-query-mcp-server, micronaut.server.port=8080, micronaut.server.read-timeout=5m, vault.uri=${VAULT_ADDR:http://localhost:8200}, vault.token=${VAULT_TOKEN}, vault.secret-path=${VAULT_SECRET_PATH:secret}
- [X] T003 [P] Create src/main/resources/logback.xml with INFO level for com.example.mcp (lifecycle events), WARN for io.micronaut, pattern including timestamp, logger, message
- [X] T004 [P] Create src/test/resources/application-test.yml overriding vault.uri to be injected per test (placeholder value; tests override programmatically)
- [X] T005 [P] Create Dockerfile with multi-stage build: stage 1 uses maven:3.9-eclipse-temurin-25 to run mvn clean package -DskipTests; stage 2 uses eclipse-temurin:25-jre-alpine, copies JAR as app.jar, runs as non-root user, EXPOSE 8080, ENTRYPOINT ["java", "-jar", "app.jar"]
- [X] T006 [P] Create docker-compose.yml with two services: vault (hashicorp/vault:1.15, dev mode with VAULT_DEV_ROOT_TOKEN_ID=dev-root-token, VAULT_DEV_LISTEN_ADDRESS=0.0.0.0:8200, ports 8200:8200, runs vault-init.sh on startup) and app (build from Dockerfile, depends_on vault, environment VAULT_ADDR=http://vault:8200 VAULT_TOKEN=dev-root-token, ports 8080:8080)
- [X] T007 [P] Create docker/vault-init.sh: wait for Vault readiness, enable KV v2 at path secret/ with `vault secrets enable -path=secret kv-v2`, seed sample-db secret with `vault kv put secret/sample-db url="jdbc:postgresql://localhost:5432/mydb" username="dbuser" password="dbpass"`

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Core classes that ALL user story phases depend on

**⚠️ CRITICAL**: No user story work can begin until this phase is complete

- [X] T008 Create src/main/java/com/example/mcp/Application.java as Micronaut entry point: public static void main calling Micronaut.run(Application.class, args) with @MicronautApplication annotation
- [X] T009 [P] Create src/main/java/com/example/mcp/config/VaultConfig.java as @ConfigurationProperties("vault") record/class with String uri, String token, String secretPath fields; used by VaultService for Vault address and authentication
- [X] T010 [P] Create src/main/java/com/example/mcp/model/JsonRpcError.java as @Serdeable record with int code and String message; used in error responses
- [X] T011 [P] Create src/main/java/com/example/mcp/model/JsonRpcRequest.java as @Serdeable record with String jsonrpc, String method, JsonNode params, @Nullable Object id; @JsonIgnoreProperties(ignoreUnknown=true) for forward compatibility
- [X] T012 [P] Create src/main/java/com/example/mcp/model/JsonRpcResponse.java as @Serdeable class with String jsonrpc="2.0", @Nullable List<Map<String,Object>> result, @Nullable JsonRpcError error, @Nullable Object id; include static factory methods success(List, id) and error(JsonRpcError, id)
- [X] T013 [P] Create src/main/java/com/example/mcp/model/QueryParams.java as @Serdeable record with String query and String credentialsName (@JsonProperty("credentials_name")); used when deserializing params for method="query"
- [X] T014 [P] Create src/main/java/com/example/mcp/model/DatabaseCredentials.java as a mutable class (NOT record) with nullable String fields url, username, password and a clear() method that sets all three fields to null; annotate @Serdeable for Vault response deserialization

**Checkpoint**: Foundation ready — all user story phases can now begin

---

## Phase 3: User Story 1 — Execute a Database Query via JSON-RPC (Priority: P1) 🎯 MVP

**Goal**: A client sends a valid JSON-RPC request with a base64-encoded SQL query and credentials name; the server fetches credentials from Vault, executes the query via JDBC, and returns results as a JSON array.

**Independent Test**: Run `QueryExecutionTest` with PostgreSQLContainer + MockServerContainer; verify a SELECT query returns correct JSON rows, a query without LIMIT is capped at 1000 rows, binary columns are omitted, and zero-row queries return an empty array.

### Implementation for User Story 1

- [X] T015 [P] [US1] Implement src/main/java/com/example/mcp/service/VaultService.java: inject VaultConfig; use Micronaut declarative @Client targeting vault.uri; define fetchCredentials(String credentialsName) method that calls GET /v1/secret/data/{credentialsName} with header X-Vault-Token from config; annotate with @Retryable(attempts="3", delay="500ms", multiplier="2.0") excluding HttpClientResponseException with status 404 and 403; parse response body to extract data.data fields into DatabaseCredentials; return null on 404; log Vault lookup start, success, and failure (never log credentials)
- [X] T016 [US1] Implement src/main/java/com/example/mcp/service/QueryService.java: inject VaultService; implement executeQuery(String base64Query, String credentialsName) that (1) base64-decodes the query using java.util.Base64.getDecoder(), (2) calls vaultService.fetchCredentials(), (3) validates credentials completeness, (4) calls DriverManager.getConnection(url, username, password) inside a try-finally where the finally block always calls credentials.clear(), (5) injects LIMIT 1000 if regex (?i)\bLIMIT\s+\d+ does not match the decoded query, (6) executes via statement.executeQuery(), (7) streams ResultSet into List<Map<String,Object>> skipping columns where getColumnType matches Types.BLOB/BINARY/VARBINARY/LONGVARBINARY, mapping nulls to null, dates/timestamps to ISO-8601 strings, stopping after 1000 rows; log connection established, query executed with row count, never log query text
- [X] T017 [US1] Implement src/main/java/com/example/mcp/controller/RpcController.java: annotate @Controller("/rpc"); implement @Post handleRpc(@Body JsonRpcRequest request) that validates jsonrpc=="2.0" and method=="query", deserializes request.params into QueryParams via ObjectMapper, calls queryService.executeQuery(), returns JsonRpcResponse.success(rows, request.id); include basic error scaffolding returning JsonRpcResponse.error() for unknown method (-32601) — comprehensive error handling added in Phase 5
- [X] T018 [US1] Write src/test/java/com/example/mcp/QueryExecutionTest.java: annotate @MicronautTest; start static PostgreSQLContainer (postgres:15-alpine) and MockServerContainer; override vault.uri to MockServer URL via @Property; seed PostgreSQL with a test table (e.g., CREATE TABLE items (id INT, name VARCHAR, data BYTEA)); configure MockServer to return valid credentials pointing to the PostgreSQL container for GET /v1/secret/data/test-db; write @Test methods: (a) valid SELECT returns correct JSON rows, (b) query without LIMIT is capped at 1000 rows when table has >1000 rows, (c) BYTEA column is absent from result, (d) zero-row SELECT returns empty array, (e) null column value appears as JSON null

**Checkpoint**: US1 is fully functional — `mvn verify -Dtest=QueryExecutionTest` passes

---

## Phase 4: User Story 2 — Secure Credential Handling (Priority: P2)

**Goal**: After JDBC connection is attempted (success or failure), all credential fields are null in the DatabaseCredentials object.

**Independent Test**: Run `CredentialSecurityTest` — verify credential fields are null after both a successful query and a failed connection attempt.

### Implementation for User Story 2

- [X] T019 [US2] Verify and update src/main/java/com/example/mcp/service/QueryService.java: confirm the DriverManager.getConnection() call is wrapped in a try block with a finally that unconditionally calls credentials.clear(); add a second try-finally or use a single finally block that covers both connection success and all exception paths; ensure clear() is also called when Vault returns incomplete credentials (before any connection attempt)
- [X] T020 [US2] Write src/test/java/com/example/mcp/CredentialSecurityTest.java: annotate @MicronautTest; use PostgreSQLContainer and MockServerContainer; write @Test methods: (a) after a successful query, verify DatabaseCredentials.url/username/password are all null by capturing the credentials object via a test-specific subclass or reflection; (b) after a failed JDBC connection (configure MockServer to return credentials with an unreachable JDBC URL), verify credentials are still cleared; confirm no credentials appear in log output captured during the test

**Checkpoint**: US2 verified — `mvn verify -Dtest=CredentialSecurityTest` passes

---

## Phase 5: User Story 3 — Error Handling and Graceful Failure (Priority: P3)

**Goal**: Every failure scenario (bad input, Vault errors, DB errors) returns a valid JSON-RPC 2.0 error response. No unhandled exceptions or server crashes.

**Independent Test**: Run `ErrorHandlingTest` covering all error scenarios — each returns a properly structured JSON-RPC error response with the correct code.

### Implementation for User Story 3

- [X] T021 [P] [US3] Update src/main/java/com/example/mcp/controller/RpcController.java: add @Error(global=true) exception handler that catches any unhandled Throwable and returns JsonRpcResponse.error(new JsonRpcError(-32603, "Internal error"), null); add handling for JSON parse failure (-32700) when @Body binding fails (use @Error on HttpRequest); add Invalid Request check (-32600) when jsonrpc != "2.0"; ensure unknown method returns -32601
- [X] T022 [P] [US3] Update src/main/java/com/example/mcp/service/QueryService.java to add input validation: if base64Query is null or blank → throw custom InvalidParamsException(-32602, "query parameter is required"); if Base64 decode throws IllegalArgumentException → throw InvalidParamsException(-32602, "query could not be decoded as base64"); if decoded query is blank → throw InvalidParamsException(-32602, "decoded query is empty"); if credentialsName is null or blank → throw InvalidParamsException(-32602, "credentials_name is required"); create InvalidParamsException as a runtime exception carrying a JsonRpcError
- [X] T023 [US3] Update src/main/java/com/example/mcp/service/VaultService.java: when fetchCredentials returns null (Vault 404) → caller throws InternalErrorException(-32603, "credentials '{name}' not found in Vault"); when @Retryable exhausts all attempts on network/5xx errors → catch and throw InternalErrorException(-32603, "Vault unavailable after retries"); after receiving credentials, if any of url/username/password is null or blank → call credentials.clear() then throw InternalErrorException(-32603, "Vault secret missing required field"); create InternalErrorException carrying a JsonRpcError
- [X] T024 [US3] Update src/main/java/com/example/mcp/service/QueryService.java: wrap DriverManager.getConnection() in try-catch for SQLException → call credentials.clear() then throw InternalErrorException(-32603, "failed to connect to database"); wrap statement.executeQuery() in try-catch for SQLException → throw InternalErrorException(-32603, "query execution failed: " + e.getMessage()); update RpcController exception handler to map InvalidParamsException → -32602 response and InternalErrorException → -32603 response, both passing through the id from the request
- [X] T025 [US3] Write src/test/java/com/example/mcp/ErrorHandlingTest.java: annotate @MicronautTest; use MockServerContainer (Vault) and PostgreSQLContainer; write @Test methods: (a) invalid base64 → -32602 response; (b) empty decoded query → -32602 response; (c) missing credentials_name → -32602 response; (d) Vault returns 404 → -32603 response; (e) Vault returns 500 three times (retry exhaustion) → -32603 response; (f) Vault secret missing 'password' key → -32603 response; (g) valid credentials but DB unreachable (wrong port) → -32603 response; (h) valid connection but invalid SQL → -32603 response; (i) unknown method → -32601 response; (j) malformed JSON body → -32700 response

**Checkpoint**: All user stories complete — `mvn verify` (all three test classes) passes

---

## Phase 6: Polish & Cross-Cutting Concerns

**Purpose**: Final validation and operational readiness checks

- [X] T026 [P] Run mvn verify from repository root and confirm all integration tests pass (QueryExecutionTest, CredentialSecurityTest, ErrorHandlingTest); fix any test failures before proceeding
- [X] T027 Run docker compose up --build, wait for both services to be healthy, then send a test request per quickstart.md (base64-encode "SELECT 1", POST to http://localhost:8080/rpc with sample-db credentials_name) and verify a valid JSON result array is returned; then run docker compose down

---

## Dependencies & Execution Order

### Phase Dependencies

- **Setup (Phase 1)**: No dependencies — can start immediately; all T002–T007 are parallel
- **Foundational (Phase 2)**: Depends on T001 (pom.xml must exist); T009–T014 are parallel
- **User Story 1 (Phase 3)**: Depends on Phase 2 completion; T015 and T016 are sequential (VaultService before QueryService); T017 depends on T016; T018 depends on T017
- **User Story 2 (Phase 4)**: Depends on Phase 3 (T016 must exist to update); T019 before T020
- **User Story 3 (Phase 5)**: Depends on Phase 4; T021–T022 are parallel; T023–T024 are sequential; T025 depends on T021–T024
- **Polish (Phase 6)**: Depends on Phase 5 completion

### User Story Dependencies

- **US1 (P1)**: Starts after Phase 2 — no dependency on US2 or US3
- **US2 (P2)**: Starts after US1 (T016) exists — verifies and strengthens QueryService credential clearing
- **US3 (P3)**: Starts after US2 — adds comprehensive error paths to components built in US1/US2

### Within Each User Story

- Models/config before services
- Services before controllers
- Implementation complete before integration test is written
- Verify test passes before moving to next story

### Parallel Opportunities

- Phase 1: T002–T007 all parallel (different files)
- Phase 2: T009–T014 all parallel (different files)
- Phase 3: T015 (VaultService) and T016 (QueryService) overlap at model level but T016 needs T015 for injection
- Phase 5: T021 (controller errors) and T022 (param validation) are parallel

---

## Parallel Example: User Story 1

```bash
# Phase 2 — launch all model files in parallel:
T009: VaultConfig.java
T010: JsonRpcError.java
T011: JsonRpcRequest.java
T012: JsonRpcResponse.java
T013: QueryParams.java
T014: DatabaseCredentials.java

# Phase 3 — then sequentially:
T015 → T016 → T017 → T018
```

---

## Implementation Strategy

### MVP First (User Story 1 Only)

1. Complete Phase 1: Setup (T001–T007)
2. Complete Phase 2: Foundational (T008–T014) — CRITICAL BLOCKER
3. Complete Phase 3: User Story 1 (T015–T018)
4. **STOP and VALIDATE**: `mvn verify -Dtest=QueryExecutionTest`
5. Run `docker compose up --build` and test manually per quickstart.md

### Incremental Delivery

1. Setup + Foundational → skeleton ready
2. US1 (T015–T018) → core query flow works end-to-end (MVP)
3. US2 (T019–T020) → credential security verified and tested
4. US3 (T021–T025) → all error paths handled and tested
5. Polish (T026–T027) → full suite green, Docker verified

### Notes

- `[P]` tasks touch different files — safe to run in parallel
- Integration tests use real containers (PostgreSQL) + MockServer (Vault) — no mocks of business logic
- No unit tests per project constitution (NON-NEGOTIABLE)
- Query text must never appear in logs — verify in T018 and T025
- Credentials must never appear in logs — verify in T020
- Commit after each task or logical group
- Stop at each checkpoint to validate the story independently before proceeding
