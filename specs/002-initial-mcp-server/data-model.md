# Data Model: Initial MCP Server Implementation

**Phase**: 1 | **Date**: 2026-03-19 | **Branch**: `002-initial-mcp-server`

---

## Entities

### JsonRpcRequest

Represents an incoming JSON-RPC 2.0 request body.

| Field | Type | Required | Constraints |
|-------|------|----------|-------------|
| `jsonrpc` | String | Yes | Must equal `"2.0"` |
| `method` | String | Yes | Must equal `"query"` for this server |
| `params` | Object | Yes | See `QueryParams` |
| `id` | String / Number / null | No | Passed through to response unchanged |

**Validation**: If `jsonrpc != "2.0"` or `method` is unknown → JSON-RPC error `-32600` (Invalid Request).

---

### QueryParams

Represents the `params` field of a `method="query"` request.

| Field | Type | Required | Constraints |
|-------|------|----------|-------------|
| `query` | String | Yes | Base64-encoded SQL string; decoded value must be non-empty |
| `credentials_name` | String | Yes | Non-empty; must resolve to a Vault secret |

**Validation**:
- `query` missing or empty → error `-32602` (Invalid params)
- Decoded query is empty string → error `-32602` (Invalid params)
- `credentials_name` missing or empty → error `-32602` (Invalid params)

---

### DatabaseCredentials

Transient object holding credentials retrieved from Vault. **Must be cleared from memory after use.**

| Field | Type | Source |
|-------|------|--------|
| `url` | String | Vault secret key `url` |
| `username` | String | Vault secret key `username` |
| `password` | String | Vault secret key `password` |

**Lifecycle**:
1. Created after successful Vault lookup
2. Used to establish JDBC connection via `DriverManager.getConnection(url, username, password)`
3. All fields set to `null` in a `finally` block immediately after connection attempt (success or failure)

**Validation**: Any of `url`, `username`, `password` null or absent in Vault secret → error `-32603` (Internal error — configuration problem).

---

### JsonRpcResponse (Success)

Returned when a query executes successfully.

| Field | Type | Value |
|-------|------|-------|
| `jsonrpc` | String | `"2.0"` |
| `result` | Array | List of `QueryResultRow` objects |
| `id` | String / Number / null | Echoed from request |

---

### JsonRpcResponse (Error)

Returned when any failure occurs.

| Field | Type | Value |
|-------|------|-------|
| `jsonrpc` | String | `"2.0"` |
| `error` | Object | See `JsonRpcError` |
| `id` | String / Number / null | Echoed from request (or `null` if request couldn't be parsed) |

---

### JsonRpcError

Nested object within an error response.

| Field | Type | Description |
|-------|------|-------------|
| `code` | Integer | JSON-RPC 2.0 error code |
| `message` | String | Human-readable error description |

**Error code mapping**:

| Code | Meaning | Triggers |
|------|---------|---------|
| `-32700` | Parse error | Request body is not valid JSON |
| `-32600` | Invalid Request | `jsonrpc != "2.0"`, missing `method` |
| `-32601` | Method not found | `method` is not `"query"` |
| `-32602` | Invalid params | Missing/empty `query` or `credentials_name`; empty decoded query |
| `-32603` | Internal error | Vault failure (after retries), DB connection failure, SQL execution failure, missing Vault secret keys |

---

### QueryResultRow

A single row from the query result set. Represented as a JSON object (`Map<String, Object>`).

**Rules**:
- Keys are column names as returned by the database
- Values are mapped to JSON-compatible types:
  - SQL integers/longs → JSON number
  - SQL floats/doubles/decimals → JSON number
  - SQL strings/chars → JSON string
  - SQL booleans → JSON boolean
  - SQL dates/timestamps → JSON string (ISO-8601 format)
  - SQL `NULL` → JSON `null`
  - SQL binary types (`BLOB`, `BINARY`, `VARBINARY`, `LONGVARBINARY`) → **omitted entirely** from the row object
- Maximum of 1000 rows in the result array

---

## State Transitions

### Request Processing Lifecycle

```
Incoming POST /rpc
       │
       ▼
 Parse JSON body
       │ parse error → JsonRpcResponse(error -32700)
       ▼
 Validate method
       │ method not "query" → JsonRpcResponse(error -32601)
       ▼
 Validate params (query, credentials_name)
       │ invalid → JsonRpcResponse(error -32602)
       ▼
 Decode base64 query
       │ decode failure or empty → JsonRpcResponse(error -32602)
       ▼
 Fetch credentials from Vault (with retry ×3 + backoff)
       │ not found → JsonRpcResponse(error -32603)
       │ all retries failed → JsonRpcResponse(error -32603)
       ▼
 Validate credentials completeness (url, username, password)
       │ missing key → JsonRpcResponse(error -32603)  [+ clear credentials]
       ▼
 Establish JDBC connection
       │ [ALWAYS: clear credentials in finally block]
       │ connection failure → JsonRpcResponse(error -32603)
       ▼
 Inject LIMIT if absent
       ▼
 Execute query
       │ SQL error → JsonRpcResponse(error -32603)
       ▼
 Stream ResultSet → List<Map<String, Object>>
 (skip binary columns, null → JSON null, max 1000 rows)
       ▼
 Return JsonRpcResponse(result: [...rows...])
```

---

## Vault Secret Structure

Secrets are stored in HashiCorp Vault KV v2. The secret path is `{secret-path}/{credentials_name}`.

**Example path**: `secret/data/mysql-credential`

**Expected secret content** (KV v2 `data.data` field):
```json
{
  "url": "jdbc:mysql://db-host:3306/mydb",
  "username": "readonly_user",
  "password": "s3cr3t"
}
```

**Vault API response** (`GET /v1/secret/data/{credentials_name}`):
```json
{
  "request_id": "...",
  "data": {
    "data": {
      "url": "jdbc:mysql://db-host:3306/mydb",
      "username": "readonly_user",
      "password": "s3cr3t"
    },
    "metadata": { ... }
  }
}
```
