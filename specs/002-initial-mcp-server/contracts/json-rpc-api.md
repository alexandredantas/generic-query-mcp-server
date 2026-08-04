# Contract: JSON-RPC 2.0 API

**Version**: 1.0 | **Date**: 2026-03-19 | **Branch**: `002-initial-mcp-server`

---

## Endpoint

```
POST /rpc
Content-Type: application/json
```

---

## Method: `query`

Executes a SQL query against a target database, using credentials retrieved from HashiCorp Vault.

### Request

```json
{
  "jsonrpc": "2.0",
  "method": "query",
  "params": {
    "query": "<base64-encoded-sql>",
    "credentials_name": "<vault-secret-name>"
  },
  "id": "<optional-correlation-id>"
}
```

**Field descriptions**:

| Field | Type | Required | Description |
|-------|------|----------|-------------|
| `jsonrpc` | String | Yes | Must be `"2.0"` |
| `method` | String | Yes | Must be `"query"` |
| `params.query` | String | Yes | Base64-encoded SQL statement (e.g., `SELECT * FROM users`) |
| `params.credentials_name` | String | Yes | Name of the Vault secret containing JDBC credentials |
| `id` | String / Number / null | No | Client-supplied correlation ID; echoed back in response |

**Example** — query `SELECT * FROM clients`:

```json
{
  "jsonrpc": "2.0",
  "method": "query",
  "params": {
    "query": "c2VsZWN0ICogZnJvbSBjbGllbnRz",
    "credentials_name": "mysql-credential"
  },
  "id": "req-001"
}
```

---

### Success Response

HTTP 200 OK

```json
{
  "jsonrpc": "2.0",
  "result": [
    {
      "id": 1,
      "name": "Acme Corp",
      "active": true,
      "created_at": "2024-01-15T10:30:00Z",
      "notes": null
    },
    {
      "id": 2,
      "name": "Globex",
      "active": false,
      "created_at": "2024-03-22T08:00:00Z",
      "notes": "Premium client"
    }
  ],
  "id": "req-001"
}
```

**Result rules**:
- `result` is always a JSON array (empty array `[]` if no rows match)
- Each element is an object where keys are column names
- Maximum 1000 elements; queries without a LIMIT clause are automatically capped
- Binary columns (`BLOB`, `BINARY`, `VARBINARY`, `LONGVARBINARY`) are omitted from row objects
- SQL `NULL` values appear as JSON `null`
- Dates and timestamps appear as ISO-8601 strings

---

### Error Responses

All errors return HTTP 200 OK with a JSON-RPC error body (per JSON-RPC 2.0 spec).

#### Parse Error (-32700)

Request body is not valid JSON.

```json
{
  "jsonrpc": "2.0",
  "error": {
    "code": -32700,
    "message": "Parse error: invalid JSON"
  },
  "id": null
}
```

#### Invalid Request (-32600)

`jsonrpc` field is not `"2.0"`, or required top-level fields are missing.

```json
{
  "jsonrpc": "2.0",
  "error": {
    "code": -32600,
    "message": "Invalid Request: missing required field 'method'"
  },
  "id": null
}
```

#### Method Not Found (-32601)

The `method` field contains an unknown method name.

```json
{
  "jsonrpc": "2.0",
  "error": {
    "code": -32601,
    "message": "Method not found: 'unknown-method'"
  },
  "id": "req-002"
}
```

#### Invalid Params (-32602)

Missing or invalid parameters (empty `query`, missing `credentials_name`, base64 decode failure, decoded query is empty).

```json
{
  "jsonrpc": "2.0",
  "error": {
    "code": -32602,
    "message": "Invalid params: 'query' parameter is required"
  },
  "id": "req-003"
}
```

```json
{
  "jsonrpc": "2.0",
  "error": {
    "code": -32602,
    "message": "Invalid params: 'query' could not be decoded as base64"
  },
  "id": "req-004"
}
```

#### Internal Error (-32603)

Server-side failures: Vault unavailable (after retries), credentials not found, incomplete credentials, database unreachable, SQL execution failure.

```json
{
  "jsonrpc": "2.0",
  "error": {
    "code": -32603,
    "message": "Internal error: credentials 'mysql-credential' not found in Vault"
  },
  "id": "req-005"
}
```

```json
{
  "jsonrpc": "2.0",
  "error": {
    "code": -32603,
    "message": "Internal error: failed to connect to database"
  },
  "id": "req-006"
}
```

```json
{
  "jsonrpc": "2.0",
  "error": {
    "code": -32603,
    "message": "Internal error: query execution failed — Table 'clients' doesn't exist"
  },
  "id": "req-007"
}
```

---

## Behavior Notes

1. **LIMIT injection**: If the decoded SQL does not contain a `LIMIT` clause (case-insensitive), the server appends ` LIMIT 1000` before execution. The client's original query is not modified.

2. **Binary column omission**: If a result set column is a binary type, it is silently omitted from that row's JSON object. Other columns in the same row are unaffected.

3. **Vault retry**: On transient Vault failures (network errors, HTTP 5xx), the server retries up to 3 times with exponential backoff before returning a `-32603` error. Vault 404 and 403 responses are not retried.

4. **Credential security**: Credentials fetched from Vault are never logged and are cleared from memory immediately after the database connection is established (or fails).

5. **Response time**: The server timeout for a complete request cycle is 5 minutes.
