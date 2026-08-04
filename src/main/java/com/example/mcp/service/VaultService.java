package com.example.mcp.service;

import com.example.mcp.config.VaultConfig;
import com.example.mcp.exception.JsonRpcException;
import com.example.mcp.model.DatabaseCredentials;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;

@Singleton
public class VaultService {

    private static final Logger log = LoggerFactory.getLogger(VaultService.class);
    private static final int MAX_RETRIES = 3;
    private static final long INITIAL_DELAY_MS = 500L;

    private final VaultConfig config;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public VaultService(VaultConfig config, ObjectMapper objectMapper) {
        this.config = config;
        this.objectMapper = objectMapper;
        try {
            this.httpClient = HttpClient.create(URI.create(config.getUri()).toURL());
        } catch (java.net.MalformedURLException e) {
            throw new IllegalArgumentException("Invalid vault URI: " + config.getUri(), e);
        }
    }

    /**
     * Fetches database credentials from Vault using the given secret name.
     * Retries up to 3 times with exponential backoff on transient failures.
     * Returns null if the secret is not found (Vault 404).
     * Throws JsonRpcException(-32603) on auth failure or retry exhaustion.
     */
    public DatabaseCredentials fetchCredentials(String credentialsName) {
        Exception lastException = null;
        long delayMs = INITIAL_DELAY_MS;

        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try {
                log.info("Vault credential lookup: name={} attempt={}", credentialsName, attempt);
                DatabaseCredentials credentials = doFetch(credentialsName);
                log.info("Vault credential lookup succeeded: name={}", credentialsName);
                return credentials;
            } catch (HttpClientResponseException e) {
                if (e.getStatus() == HttpStatus.NOT_FOUND) {
                    log.warn("Vault secret not found: name={}", credentialsName);
                    return null;
                }
                if (e.getStatus() == HttpStatus.FORBIDDEN || e.getStatus() == HttpStatus.UNAUTHORIZED) {
                    log.error("Vault authentication failed: status={}", e.getStatus());
                    throw new JsonRpcException(-32603, "Vault authentication failed");
                }
                log.warn("Vault lookup attempt {} failed with status {}: {}", attempt, e.getStatus(), e.getMessage());
                lastException = e;
            } catch (JsonRpcException e) {
                throw e;
            } catch (Exception e) {
                log.warn("Vault lookup attempt {} failed: {}", attempt, e.getMessage());
                lastException = e;
            }

            if (attempt < MAX_RETRIES) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new JsonRpcException(-32603, "Vault lookup interrupted");
                }
                delayMs *= 2;
            }
        }

        log.error("Vault lookup exhausted {} retries for name={}", MAX_RETRIES, credentialsName);
        throw new JsonRpcException(-32603, "Vault unavailable after " + MAX_RETRIES + " retries");
    }

    private DatabaseCredentials doFetch(String credentialsName) throws Exception {
        String path = "/v1/" + config.getSecretPath() + "/data/" + credentialsName;
        HttpRequest<?> request = HttpRequest.GET(path)
            .header("X-Vault-Token", config.getToken());

        HttpResponse<String> response = httpClient.toBlocking().exchange(request, String.class);

        JsonNode root = objectMapper.readTree(response.body());
        JsonNode dataNode = root.path("data").path("data");

        if (dataNode.isMissingNode() || dataNode.isNull()) {
            throw new JsonRpcException(-32603, "Vault secret has unexpected structure");
        }

        return objectMapper.treeToValue(dataNode, DatabaseCredentials.class);
    }
}
