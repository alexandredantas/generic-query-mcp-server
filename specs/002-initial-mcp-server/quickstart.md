# Quickstart: Initial MCP Server

**Branch**: `002-initial-mcp-server` | **Date**: 2026-03-19

---

## Prerequisites

- Java 25+
- Maven 3.9+
- Docker + Docker Compose

---

## Run with Docker Compose (recommended)

Starts the MCP server alongside a HashiCorp Vault dev instance with a pre-seeded sample credential.

```bash
docker compose up --build
```

The Vault init script automatically:
1. Enables the KV v2 secrets engine at `secret/`
2. Seeds a sample secret at `secret/data/sample-db` with placeholder JDBC credentials

After startup:
- MCP server: `http://localhost:8080/rpc`
- Vault UI: `http://localhost:8200` (token: `dev-root-token`)

---

## Run locally (development)

```bash
# Start Vault in dev mode separately
docker run --rm -p 8200:8200 \
  -e VAULT_DEV_ROOT_TOKEN_ID=dev-root-token \
  -e VAULT_DEV_LISTEN_ADDRESS=0.0.0.0:8200 \
  hashicorp/vault:1.15

# Seed a sample credential (requires vault CLI)
export VAULT_ADDR=http://localhost:8200
export VAULT_TOKEN=dev-root-token
vault secrets enable -path=secret kv-v2
vault kv put secret/sample-db \
  url="jdbc:postgresql://localhost:5432/mydb" \
  username="dbuser" \
  password="dbpass"

# Run the application
VAULT_ADDR=http://localhost:8200 VAULT_TOKEN=dev-root-token mvn mn:run
```

---

## Send a test request

```bash
# Encode a SQL query as base64
QUERY=$(echo -n "SELECT 1" | base64)

curl -s -X POST http://localhost:8080/rpc \
  -H "Content-Type: application/json" \
  -d "{
    \"jsonrpc\": \"2.0\",
    \"method\": \"query\",
    \"params\": {
      \"query\": \"$QUERY\",
      \"credentials_name\": \"sample-db\"
    },
    \"id\": \"test-1\"
  }" | jq .
```

**Expected response**:
```json
{
  "jsonrpc": "2.0",
  "result": [
    { "1": 1 }
  ],
  "id": "test-1"
}
```

---

## Run integration tests

```bash
mvn verify
```

Tests require Docker (for TestContainers). On first run, Docker images for PostgreSQL and MockServer are pulled automatically.

---

## Configuration reference

All configuration is in `src/main/resources/application.yml`. Values can be overridden via environment variables:

| Environment Variable | Default | Description |
|---------------------|---------|-------------|
| `VAULT_ADDR` | `http://localhost:8200` | HashiCorp Vault address |
| `VAULT_TOKEN` | *(required)* | Vault static token for authentication |
| `VAULT_SECRET_PATH` | `secret` | KV v2 secrets engine mount path |
| `MICRONAUT_SERVER_PORT` | `8080` | HTTP server port |
