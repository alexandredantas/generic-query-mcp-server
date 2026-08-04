#!/bin/sh
set -e

export VAULT_ADDR=http://127.0.0.1:8200
export VAULT_TOKEN=dev-root-token

echo "Waiting for Vault to be ready..."
until vault status -address="${VAULT_ADDR}" > /dev/null 2>&1; do
  sleep 1
done

echo "Enabling KV v2 secrets engine..."
vault secrets enable -path=secret kv-v2 2>/dev/null || echo "KV v2 already enabled at secret/"

echo "Seeding sample credential..."
vault kv put secret/sample-db \
  url="jdbc:postgresql://localhost:5432/mydb" \
  username="dbuser" \
  password="dbpass"

echo "Vault initialization complete."
