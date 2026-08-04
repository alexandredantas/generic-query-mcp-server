package com.example.mcp;

import com.example.mcp.model.DatabaseCredentials;
import com.example.mcp.service.VaultService;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.containers.MockServerContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;
import static org.mockserver.model.JsonBody.json;

@MicronautTest(rebuildContext = true, environments = "credential-security")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CredentialSecurityTest implements TestPropertyProvider {

    static final PostgreSQLContainer<?> postgres;
    static final MockServerContainer mockServer;

    static {
        postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("securitydb")
            .withUsername("secuser")
            .withPassword("secpass");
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

    @Inject
    CapturingVaultService capturingVaultService;

    @BeforeAll
    void setUpDatabase() throws Exception {
        try (Connection conn = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE IF NOT EXISTS secure_items (id INT, val VARCHAR(50))");
            stmt.execute("INSERT INTO secure_items VALUES (1, 'secret')");
        }
    }

    @BeforeEach
    void setupMockServer() {
        capturingVaultService.reset();

        org.mockserver.client.MockServerClient msc =
            new org.mockserver.client.MockServerClient("localhost", mockServer.getServerPort());
        msc.reset();

        msc.when(request()
                .withMethod("GET")
                .withPath("/v1/secret/data/secure-db")
                .withHeader("X-Vault-Token", "test-vault-token"))
            .respond(response()
                .withStatusCode(200)
                .withContentType(org.mockserver.model.MediaType.APPLICATION_JSON)
                .withBody(json("""
                    {
                      "data": {
                        "data": {
                          "url": "%s",
                          "username": "%s",
                          "password": "%s"
                        }
                      }
                    }
                    """.formatted(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()))));
    }

    @Test
    void credentialsAreClearedAfterSuccessfulQuery() {
        String b64Query = Base64.getEncoder().encodeToString("SELECT id FROM secure_items".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"secure-db"},"id":"sec1"}
            """.formatted(b64Query).strip();

        String response = client.toBlocking().retrieve(
            HttpRequest.POST("/rpc", body).contentType(MediaType.APPLICATION_JSON));

        assertTrue(response.contains("\"result\""), "Expected successful result: " + response);

        DatabaseCredentials captured = capturingVaultService.getLastCredentials();
        assertNotNull(captured, "Expected VaultService to have returned credentials");
        assertTrue(captured.isCleared(), "Credentials must be cleared after query");
        assertNull(captured.getUrl(), "url must be null after clearing");
        assertNull(captured.getUsername(), "username must be null after clearing");
        assertNull(captured.getPassword(), "password must be null after clearing");
    }

    @Test
    void credentialsAreClearedAfterFailedConnection() {
        // Return credentials with an unreachable JDBC URL
        org.mockserver.client.MockServerClient msc =
            new org.mockserver.client.MockServerClient("localhost", mockServer.getServerPort());
        msc.reset();
        msc.when(request()
                .withMethod("GET")
                .withPath("/v1/secret/data/bad-db")
                .withHeader("X-Vault-Token", "test-vault-token"))
            .respond(response()
                .withStatusCode(200)
                .withContentType(org.mockserver.model.MediaType.APPLICATION_JSON)
                .withBody(json("""
                    {"data":{"data":{"url":"jdbc:postgresql://localhost:19999/nonexistent","username":"u","password":"p"}}}
                    """)));

        String b64Query = Base64.getEncoder().encodeToString("SELECT 1".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"bad-db"},"id":"sec2"}
            """.formatted(b64Query).strip();

        String response = client.toBlocking().retrieve(
            HttpRequest.POST("/rpc", body).contentType(MediaType.APPLICATION_JSON));

        assertTrue(response.contains("\"error\""), "Expected error due to bad DB: " + response);

        DatabaseCredentials captured = capturingVaultService.getLastCredentials();
        assertNotNull(captured, "Expected VaultService to have returned credentials");
        assertTrue(captured.isCleared(), "Credentials must be cleared even after failed connection");
    }

    /**
     * Test double that wraps VaultService and captures the last returned DatabaseCredentials.
     * This allows tests to verify that credentials are cleared after use.
     */
    @Singleton
    @Replaces(VaultService.class)
    @Requires(env = "credential-security")
    static class CapturingVaultService extends VaultService {

        private final AtomicReference<DatabaseCredentials> lastCredentials = new AtomicReference<>();

        @Inject
        public CapturingVaultService(
                com.example.mcp.config.VaultConfig config,
                com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
            super(config, objectMapper);
        }

        @Override
        public DatabaseCredentials fetchCredentials(String credentialsName) {
            DatabaseCredentials credentials = super.fetchCredentials(credentialsName);
            lastCredentials.set(credentials);
            return credentials;
        }

        public DatabaseCredentials getLastCredentials() {
            return lastCredentials.get();
        }

        public void reset() {
            lastCredentials.set(null);
        }
    }
}
