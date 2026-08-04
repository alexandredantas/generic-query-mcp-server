package com.example.mcp.config;

import io.micronaut.context.annotation.ConfigurationProperties;

@ConfigurationProperties("vault")
public class VaultConfig {

    private String uri = "http://localhost:8200";
    private String token;
    private String secretPath = "secret";

    public String getUri() {
        return uri;
    }

    public void setUri(String uri) {
        this.uri = uri;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public String getSecretPath() {
        return secretPath;
    }

    public void setSecretPath(String secretPath) {
        this.secretPath = secretPath;
    }
}
