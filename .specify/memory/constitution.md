# Generic Query MCP Server Constitution

This project is a Java MCP Server implemented using Micronaut Framework that exposes a REST endpoint receiving a JSON-RPC payload. The server is responsible for executing a query against a database and return records as a valid json output.

## Core Principles

### Integration test (NON-NEGOTIABLE)
Each endpoint is tested receiving a valid payload and executing the application flow end-to-end, mocking only the very external resources like databases, third-party integrations, etc. However, even external resources MUST be tested using some kind of mock server or containeirezed to test if deserialization logic is working correctly. Use technologies like [Mock Server](https://www.mock-server.com/), [TestContainers](https://testcontainers.com/) and others like that to produce this effect.

NO UNIT TESTS ARE ALLOWED! (NON-NEGOTIABLE)

## Security Requirements
No user credentials MUST be held in memory, After setting up the connection, any reference to user credentials must be cleaned from memory

## Governance
All features must existing in its own feature branch and in the end a pull request is sent for review.

**Version**: 1.0.0 | **Ratified**: - | **Last Amended**: -
