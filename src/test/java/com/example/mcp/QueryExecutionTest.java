package com.example.mcp;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import org.mockserver.client.MockServerClient;
import org.testcontainers.containers.MockServerContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;
import static org.mockserver.model.JsonBody.json;

@MicronautTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class QueryExecutionTest implements TestPropertyProvider {

    static final PostgreSQLContainer<?> postgres;
    static final MockServerContainer mockServer;

    static {
        postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withDatabaseName("testdb")
            .withUsername("testuser")
            .withPassword("testpass");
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

    @BeforeAll
    void setUpDatabase() throws Exception {
        try (Connection conn = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE IF NOT EXISTS items (id INT, name VARCHAR(100), data BYTEA, notes VARCHAR(200))");
            stmt.execute("DELETE FROM items");
            // Insert 1005 rows to test LIMIT cap
            for (int i = 1; i <= 1005; i++) {
                stmt.execute("INSERT INTO items(id, name, notes) VALUES (" + i + ", 'item-" + i + "', " + (i % 50 == 0 ? "NULL" : "'note-" + i + "'") + ")");
            }
        }
    }

    @BeforeEach
    void setupMockServer() {
        mockServerClient = new MockServerClient("localhost", mockServer.getServerPort());
        mockServerClient.reset();

        // Default: return valid credentials pointing to PostgreSQL test container
        mockServerClient
            .when(request()
                .withMethod("GET")
                .withPath("/v1/secret/data/test-db")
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
    void validSelectQueryReturnsJsonRows() {
        String b64Query = Base64.getEncoder().encodeToString("SELECT id, name FROM items WHERE id = 1".getBytes());

        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"test-db"},"id":"t1"}
            """.formatted(b64Query).strip();

        HttpResponse<String> response = client.toBlocking().exchange(
            HttpRequest.POST("/rpc", body).contentType(MediaType.APPLICATION_JSON), String.class);

        assertEquals(200, response.getStatus().getCode());
        String json = response.body();
        assertNotNull(json);
        assertTrue(json.contains("\"result\""), "Expected result field in: " + json);
        assertTrue(json.contains("\"id\":1") || json.contains("\"id\": 1"), "Expected row id=1 in: " + json);
        assertTrue(json.contains("item-1"), "Expected name 'item-1' in: " + json);
        assertFalse(json.contains("\"error\""), "Unexpected error in: " + json);
    }

    @Test
    void queryWithoutLimitIsCappedAt1000Rows() {
        String b64Query = Base64.getEncoder().encodeToString("SELECT id FROM items ORDER BY id".getBytes());

        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"test-db"},"id":"t2"}
            """.formatted(b64Query).strip();

        HttpResponse<String> response = client.toBlocking().exchange(
            HttpRequest.POST("/rpc", body).contentType(MediaType.APPLICATION_JSON), String.class);

        String json = response.body();
        // Count occurrences of "\"id\":" to estimate row count
        long rowCount = json.chars().filter(c -> c == '{').count() - 1; // subtract the outer response object
        // We inserted 1005 rows; should be capped at 1000
        assertTrue(rowCount <= 1000, "Expected at most 1000 rows, got roughly: " + rowCount);
        assertTrue(rowCount > 0, "Expected at least some rows");
    }

    @Test
    void binaryColumnIsAbsentFromResult() {
        // Update one row to have a BYTEA value
        try (Connection conn = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement stmt = conn.createStatement()) {
            stmt.execute("UPDATE items SET data = '\\xDEADBEEF'::bytea WHERE id = 1");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        String b64Query = Base64.getEncoder().encodeToString("SELECT id, name, data FROM items WHERE id = 1".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"test-db"},"id":"t3"}
            """.formatted(b64Query).strip();

        HttpResponse<String> response = client.toBlocking().exchange(
            HttpRequest.POST("/rpc", body).contentType(MediaType.APPLICATION_JSON), String.class);

        String json = response.body();
        assertTrue(json.contains("\"result\""), "Expected result in: " + json);
        assertFalse(json.contains("\"data\""), "Binary 'data' column should be absent from result: " + json);
        assertTrue(json.contains("\"name\""), "Non-binary 'name' column should be present: " + json);
    }

    @Test
    void zeroRowQueryReturnsEmptyArray() {
        String b64Query = Base64.getEncoder().encodeToString("SELECT id FROM items WHERE id = -999".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"test-db"},"id":"t4"}
            """.formatted(b64Query).strip();

        HttpResponse<String> response = client.toBlocking().exchange(
            HttpRequest.POST("/rpc", body).contentType(MediaType.APPLICATION_JSON), String.class);

        String json = response.body();
        assertTrue(json.contains("\"result\":[]"), "Expected empty array for zero rows in: " + json);
    }

    @Test
    void nullColumnValueAppearsAsJsonNull() {
        String b64Query = Base64.getEncoder().encodeToString("SELECT id, notes FROM items WHERE id = 50".getBytes());
        String body = """
            {"jsonrpc":"2.0","method":"query","params":{"query":"%s","credentials_name":"test-db"},"id":"t5"}
            """.formatted(b64Query).strip();

        HttpResponse<String> response = client.toBlocking().exchange(
            HttpRequest.POST("/rpc", body).contentType(MediaType.APPLICATION_JSON), String.class);

        String json = response.body();
        // Row id=50 has notes=NULL (set in beforeAll)
        assertTrue(json.contains("\"notes\":null"), "Expected null notes value in: " + json);
    }
}
