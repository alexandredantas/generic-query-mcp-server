# Feature Specification: Initial MCP Server Implementation

**Feature Branch**: `002-initial-mcp-server`
**Created**: 2026-03-19
**Status**: Draft
**Input**: User description: "Implement the initial version of the MCP server"

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Execute a Database Query via JSON-RPC (Priority: P1)

A client (AI agent or tool) sends a JSON-RPC 2.0 request to the MCP server containing a base64-encoded SQL query and a credentials name. The server decodes the query, retrieves the database credentials from HashiCorp Vault, connects to the target database via JDBC, executes the query, and returns the results as structured JSON.

**Why this priority**: This is the core capability of the MCP server — without it, the server has no value. All other stories build on top of this.

**Independent Test**: Can be fully tested by sending a valid JSON-RPC payload to the endpoint with a containerized database and a mock Vault server, verifying that query results are returned in the expected JSON format.

**Acceptance Scenarios**:

1. **Given** a running MCP server and a valid JSON-RPC request with a base64-encoded SELECT query and a valid `credentials_name`, **When** the request is received, **Then** the server decodes the query, fetches credentials from Vault, executes the query against the target database, and returns a JSON array of row objects where each column is a key.

2. **Given** a query that returns more than 1000 rows and no LIMIT clause is present, **When** the server executes the query, **Then** the result set is automatically limited to 1000 rows.

3. **Given** a query that already contains a LIMIT clause, **When** the server executes the query, **Then** the existing LIMIT is respected and not overridden.

4. **Given** a result set that includes binary column values, **When** the server serializes the results, **Then** binary columns are omitted from the JSON output without causing errors.

---

### User Story 2 - Secure Credential Handling (Priority: P2)

After the server retrieves database credentials from HashiCorp Vault and establishes the JDBC connection, all in-memory references to those credentials (URL, username, password) are cleared so that sensitive data is not retained beyond its necessary lifetime.

**Why this priority**: Security is a non-negotiable requirement. Credentials lingering in memory create exposure risk if the process is inspected or dumped.

**Independent Test**: Can be tested by verifying that after a query executes, no credential values are accessible via the credential objects used during connection setup.

**Acceptance Scenarios**:

1. **Given** a successful query execution, **When** the JDBC connection has been established and the query completed, **Then** all credential fields (URL, username, password) retrieved from Vault are cleared from memory.

2. **Given** a failed connection attempt (e.g., invalid JDBC URL), **When** the connection setup fails, **Then** credentials are still cleared from memory before the error response is returned.

---

### User Story 3 - Error Handling and Graceful Failure (Priority: P3)

When something goes wrong — invalid credentials name, Vault unavailable, invalid base64 query, database unreachable, or malformed SQL — the server returns a meaningful JSON-RPC error response rather than crashing or returning an opaque failure.

**Why this priority**: Proper error handling is essential for clients to understand what went wrong and take corrective action, but it does not block the core query flow.

**Independent Test**: Can be tested by sending malformed or invalid payloads and verifying that the response conforms to the JSON-RPC 2.0 error structure with an appropriate error code and message.

**Acceptance Scenarios**:

1. **Given** a request with an invalid or missing `credentials_name` (not found in Vault), **When** the server processes it, **Then** a JSON-RPC error response is returned with a descriptive message.

5. **Given** Vault is temporarily unavailable, **When** the server attempts to retrieve credentials, **Then** the server retries up to 3 times with exponential backoff before returning a JSON-RPC error response.

2. **Given** a request with a malformed base64 string as the query, **When** the server attempts to decode it, **Then** a JSON-RPC error response is returned indicating the query could not be decoded.

3. **Given** a request with a valid query but the database is unreachable, **When** the server attempts to connect, **Then** a JSON-RPC error response is returned with a descriptive message.

4. **Given** a request with a syntactically invalid SQL statement, **When** the database rejects the query, **Then** a JSON-RPC error response is returned with the database error details.

---

### Edge Cases

- When the SQL query decodes to an empty string, the server returns a JSON-RPC error immediately without attempting a connection.
- When a Vault secret exists but is missing one of the required keys (`url`, `username`, or `password`), the server returns a JSON-RPC error immediately without attempting a connection.
- What happens when a query returns zero rows — the response is an empty JSON array.
- What happens when the result set contains a column with a null value — null values are represented as JSON `null`.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: The server MUST expose a JSON-RPC 2.0 endpoint that accepts requests with `method: "query"`.
- **FR-002**: The endpoint MUST accept a `params` object containing `query` (base64-encoded SQL) and `credentials_name` (string identifier for the Vault secret).
- **FR-003**: The server MUST decode the base64-encoded query before execution.
- **FR-004**: The server MUST authenticate to HashiCorp Vault using a static token provided in the application configuration file, then retrieve database credentials using the provided `credentials_name`, reading the `url`, `username`, and `password` fields from the secret.
- **FR-005**: The server MUST establish a JDBC connection to the target database using the retrieved credentials.
- **FR-006**: The server MUST execute the SQL query using a prepared statement.
- **FR-007**: The server MUST automatically append a LIMIT of 1000 rows to queries that do not already contain a LIMIT clause.
- **FR-008**: The server MUST return query results as a JSON array where each element is an object with column names as keys and column values as JSON-compatible values.
- **FR-009**: The server MUST omit binary column values from the JSON output.
- **FR-010**: The server MUST clear all credential values (URL, username, password) from memory after the JDBC connection attempt completes, regardless of whether the connection succeeded or failed.
- **FR-011**: The server MUST return a JSON-RPC 2.0 compliant error response for any failure scenario (decoding error, Vault unavailability, database connection failure, query execution failure).
- **FR-012**: Null column values MUST be represented as JSON `null` in the output.
- **FR-013**: The server MUST return a JSON-RPC error immediately (without attempting a database connection) if the decoded query is an empty string.
- **FR-014**: The server MUST return a JSON-RPC error immediately (without attempting a database connection) if the Vault secret is missing any of the required keys (`url`, `username`, or `password`).
- **FR-015**: The server MUST log key lifecycle events: request received, Vault credential lookup, database connection established, query executed, and all error conditions. Query text MUST NOT be logged to avoid leaking sensitive data.
- **FR-016**: On Vault communication failure, the server MUST retry the request up to 3 times using exponential backoff. If all retries are exhausted, the server MUST return a JSON-RPC error response.

### Key Entities

- **JSON-RPC Request**: Represents an incoming request with `jsonrpc`, `method`, and `params` fields. Params contain `query` (base64 string) and `credentials_name` (string).
- **JSON-RPC Response**: The structured response containing either a `result` (array of row objects) or an `error` object with `code` and `message`.
- **Database Credentials**: Transient object holding `url`, `username`, and `password` retrieved from Vault. Must be cleared after use.
- **Query Result Row**: A map of column name to column value representing a single database row.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: A valid JSON-RPC query request returns a structured JSON response within 5 minutes for result sets up to 1000 rows.
- **SC-002**: Query results containing more than 1000 rows are automatically capped at 1000 rows in the response.
- **SC-003**: All error scenarios produce a valid JSON-RPC 2.0 error response — no scenario results in an unstructured failure or server crash.
- **SC-004**: Credential values are not accessible in memory after the database connection attempt completes (success or failure).
- **SC-005**: Binary column values are never present in the JSON output — their absence does not cause other columns to be dropped.
- **SC-006**: The server correctly handles queries returning zero rows by returning an empty JSON array.

## Clarifications

### Session 2026-03-19

- Q: How does the server authenticate to HashiCorp Vault? → A: Static token — the Vault token is provided directly in the application configuration file.
- Q: What happens when the query decodes to an empty string, or when a Vault secret is missing a required key? → A: Both are treated as invalid input — return a JSON-RPC error immediately, before any connection attempt.
- Q: What are the logging expectations for the server? → A: Log errors and key lifecycle events (request received, Vault credential lookup, connection established, query executed, errors).
- Q: How should the server handle transient Vault unavailability? → A: Retry up to 3 times with exponential backoff, then return a JSON-RPC error.
- Q: What is the response time target for a query request? → A: Up to 5 minutes.

## Assumptions

- The HashiCorp Vault connection parameters (address and static token) are provided via the application configuration file.
- The JDBC driver for the target database is assumed to be available in the server's classpath at runtime — driver management is outside scope for this feature.
- The JSON-RPC endpoint is unauthenticated at the transport level for this initial version; access control is assumed to be handled by the infrastructure layer.
- The server operates as a single-instance service for this initial version; connection pooling and horizontal scaling are out of scope.
- The `id` field of JSON-RPC requests is passed through to responses but is not used for correlation tracking in this version.
