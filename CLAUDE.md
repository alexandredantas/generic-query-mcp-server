# generic_query_mcp_server Development Guidelines

## Project Overview

Generic Query MCP Server is a Java application capable of querying different databases given JDBC drivers are available in the classpath.


## Prompt and rules improvement

If an error is made during thinking process that contradicts an existing prompt or rule and is fixed after an interaction with a human the existing prompt or rule MUST be rewritten to reflect the fixed answer.

## Active Technologies
- Java 25 + Micronaut 4.8.0 (HTTP server Netty, HTTP client, serde-jackson, retry), Logback/SLF4J, TestContainers 1.20.1, MockServer 5.15.0 (002-initial-mcp-server)
- No persistent storage — JDBC connections created on-demand per request using credentials from Vault (002-initial-mcp-server)

- Java 17 + Micronaut 4.6.3 (HTTP server Netty, HTTP client, serde-jackson, retry), Logback/SLF4J, TestContainers 1.20.1, MockServer 5.15.0 (002-initial-mcp-server)

## Project Structure

```text
src/
tests/
```

## Commands

### Setup
```bash
mvn dependency:resolve
```

### Development
```bash
# Run the server (requires VAULT_TOKEN env var)
mvn mn:run

# Run all integration tests
mvn verify

# Run a single test class
mvn verify -Dtest=QueryExecutionTest
mvn verify -Dtest=CredentialSecurityTest
mvn verify -Dtest=ErrorHandlingTest

# Build Docker image and run with Vault
docker compose up --build
docker compose down
```

## Key Implementation Notes

- `com.fasterxml.jackson.databind.ObjectMapper` is exposed as a Micronaut bean via `JacksonConfig` factory (NOT via `io.micronaut.json.JsonMapper` — that requires `@Serdeable` on all serialized types)
- `RpcController.handleRpc` uses `@ExecuteOn(TaskExecutors.BLOCKING)` to avoid blocking Netty event loop threads when calling VaultService
- `micronaut.server.read-timeout` must be an Integer (seconds), not a duration string like "5m"
- `CapturingVaultService` in `CredentialSecurityTest` uses `@Requires(env = "credential-security")` to prevent it from being picked up in other test contexts; `@MicronautTest(environments = "credential-security")` activates it only in that test class
- Test JDBC URLs for "unreachable DB" scenarios must use `localhost:19999` (connection refused) rather than `192.0.2.1` (unroutable IP that causes timeouts)

## Code Style

Java 17: Follow standard conventions

## Recent Changes
- 002-initial-mcp-server: Added Java 25 + Micronaut 4.8.0 (HTTP server Netty, HTTP client, serde-jackson, retry), Logback/SLF4J, TestContainers 1.20.1, MockServer 5.15.0

- 002-initial-mcp-server: Added Java 17 + Micronaut 4.6.3 (HTTP server Netty, HTTP client, serde-jackson, retry), Logback/SLF4J, TestContainers 1.20.1, MockServer 5.15.0

<!-- MANUAL ADDITIONS START -->
<!-- MANUAL ADDITIONS END -->
