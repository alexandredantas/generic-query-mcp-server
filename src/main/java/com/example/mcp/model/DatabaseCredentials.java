package com.example.mcp.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Transient object holding JDBC credentials retrieved from Vault.
 * Fields MUST be cleared (set to null) after use via {@link #clear()}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class DatabaseCredentials {

    private String url;
    private String username;
    private String password;

    public String getUrl() {
        return url;
    }

    @JsonProperty("url")
    public void setUrl(String url) {
        this.url = url;
    }

    public String getUsername() {
        return username;
    }

    @JsonProperty("username")
    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    @JsonProperty("password")
    public void setPassword(String password) {
        this.password = password;
    }

    /**
     * Clears all credential fields from memory.
     * Must be called in a finally block after connection setup.
     */
    public void clear() {
        this.url = null;
        this.username = null;
        this.password = null;
    }

    /**
     * Returns true if all credential fields have been cleared.
     */
    public boolean isCleared() {
        return url == null && username == null && password == null;
    }

    /**
     * Returns true if all required credential fields are present and non-blank.
     */
    public boolean isComplete() {
        return url != null && !url.isBlank()
            && username != null && !username.isBlank()
            && password != null && !password.isBlank();
    }
}
