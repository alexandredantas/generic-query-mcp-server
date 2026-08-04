package com.example.mcp;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockserver.client.MockServerClient;
import org.testcontainers.containers.MockServerContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;
import static org.mockserver.model.JsonBody.json;

@MicronautTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ErrorHandlingTest implements TestPropertyProvider {

    static final PostgreSQLContainer<?> postgres;
    static final MockServerContainer mockServer;

    static {
        postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("errdb")
            .withUsername("erruser")
            .withPassword("errpass");
        mockServer = new MockServerContainer(DockerImageName.parse("mockserver/mockserver:5.15.0"));
        postgres.start();
        mockServer.start();
    }

    @Override
    public Map<String, String> getProperties() {
        return Map.of("vault.uri", "http://localhost:" + mockServer.getServerPort());
    }

    @Inject
    @Client("/")
    HttpClient client;

    private MockServerClient mockServerClient;

    @BeforeEach
    void resetMockServer() {
        mockServerClient = new MockServerClient("localhost", mockServer.getServerPort());
        mockServerClient.reset();
    }

    // ─── Helper ───────────────────────────────────────────────────────────────

    private String post(String body) {
        return client.toBlocking().retrieve(
            HttpRequest.POST("/rpc", body).contentType(MediaType.APPLICATION_JSON));
    }

    private void assertErrorCode(String response, int expectedCode) {
        assertTrue(response.contains("\"error\""), "Expected error field in: " + response);
        assertTrue(response.contains("\"code\":" + expectedCode),
            "Expected error code " + expectedCode + " in: " + response);
    }

    // ─── Test cases ───────────────────────────────────────────────────────────

    @Test
    void invalidBase64QueryReturns32602() {
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"!!!not-base64!!!","credentials_name":"x"},"id":"e1"}
            """.strip();
        assertErrorCode(post(body), -32602);
    }

    @Test
    void emptyDecodedQueryReturns32602() {
        // Base64 of empty string
        String b64Empty = Base64.getEncoder().encodeToString("".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"x"},"id":"e2"}
            """.formatted(b64Empty).strip();
        assertErrorCode(post(body), -32602);
    }

    @Test
    void missingCredentialsNameReturns32602() {
        String b64Query = Base64.getEncoder().encodeToString("SELECT 1".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":""},"id":"e3"}
            """.formatted(b64Query).strip();
        assertErrorCode(post(body), -32602);
    }

    @Test
    void vault404Returns32603() {
        mockServerClient
            .when(request().withMethod("GET").withPath("/v1/secret/data/missing-cred"))
            .respond(response().withStatusCode(404));

        String b64Query = Base64.getEncoder().encodeToString("SELECT 1".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"missing-cred"},"id":"e4"}
            """.formatted(b64Query).strip();
        assertErrorCode(post(body), -32603);
    }

    @Test
    void vaultRetryExhaustionReturns32603() {
        // Vault returns 500 every time — triggers retry ×3 then fails
        mockServerClient
            .when(request().withMethod("GET").withPath("/v1/secret/data/flaky-cred"))
            .respond(response().withStatusCode(500).withBody("Internal Server Error"));

        String b64Query = Base64.getEncoder().encodeToString("SELECT 1".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"flaky-cred"},"id":"e5"}
            """.formatted(b64Query).strip();
        String response = post(body);
        assertErrorCode(response, -32603);
        assertTrue(response.contains("retries"), "Response should mention retries: " + response);
    }

    @Test
    void vaultSecretMissingPasswordKeyReturns32603() {
        // Secret exists but missing 'password' field
        mockServerClient
            .when(request().withMethod("GET").withPath("/v1/secret/data/incomplete-cred"))
            .respond(response()
                .withStatusCode(200)
                .withContentType(org.mockserver.model.MediaType.APPLICATION_JSON)
                .withBody(json("""
                    {"data":{"data":{"url":"jdbc:postgresql://localhost/db","username":"u"}}}
                    """)));

        String b64Query = Base64.getEncoder().encodeToString("SELECT 1".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"incomplete-cred"},"id":"e6"}
            """.formatted(b64Query).strip();
        assertErrorCode(post(body), -32603);
    }

    @Test
    void unreachableDatabaseReturns32603() {
        // Credentials point to an unreachable host
        mockServerClient
            .when(request().withMethod("GET").withPath("/v1/secret/data/unreachable-db"))
            .respond(response()
                .withStatusCode(200)
                .withContentType(org.mockserver.model.MediaType.APPLICATION_JSON)
                .withBody(json("""
                    {"data":{"data":{"url":"jdbc:postgresql://localhost:19999/nodb","username":"u","password":"p"}}}
                    """)));

        String b64Query = Base64.getEncoder().encodeToString("SELECT 1".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"unreachable-db"},"id":"e7"}
            """.formatted(b64Query).strip();
        assertErrorCode(post(body), -32603);
    }

    @Test
    void invalidSqlReturns32603() {
        // Real DB with real credentials but invalid SQL
        mockServerClient
            .when(request().withMethod("GET").withPath("/v1/secret/data/real-db"))
            .respond(response()
                .withStatusCode(200)
                .withContentType(org.mockserver.model.MediaType.APPLICATION_JSON)
                .withBody(json("""
                    {"data":{"data":{"url":"%s","username":"%s","password":"%s"}}}
                    """.formatted(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()))));

        String b64Query = Base64.getEncoder().encodeToString("SELECT * FROM nonexistent_table_xyz".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"real-db"},"id":"e8"}
            """.formatted(b64Query).strip();
        assertErrorCode(post(body), -32603);
    }

    @Test
    void unknownMethodReturns32601() {
        String body = """
            {"jsonrpc":"2.0","method":"nonexistent","params":{},"id":"e9"}
            """.strip();
        assertErrorCode(post(body), -32601);
    }

    @Test
    void malformedJsonBodyReturns32700() {
        // Send raw non-JSON bytes
        String malformed = "this is not json at all {{{";
        String response = client.toBlocking().retrieve(
            HttpRequest.POST("/rpc", malformed).contentType(MediaType.APPLICATION_JSON));
        assertErrorCode(response, -32700);
    }

    @Test
    void invalidJsonRpcVersionReturns32600() {
        String b64Query = Base64.getEncoder().encodeToString("SELECT 1".getBytes());
        String body = """
            {"jsonrpc":"1.0","method":"query","params":{"query":"%s","credentials_name":"x"},"id":"e10"}
            """.formatted(b64Query).strip();
        assertErrorCode(post(body), -32600);
    }
}
