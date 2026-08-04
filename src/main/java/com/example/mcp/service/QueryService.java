package com.example.mcp.service;

import com.example.mcp.exception.JsonRpcException;
import com.example.mcp.model.DatabaseCredentials;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

@Singleton
public class QueryService {

  private static final Logger log = LoggerFactory.getLogger(QueryService.class);
  private static final int MAX_ROWS = 1000;
  private static final Pattern LIMIT_PATTERN = Pattern.compile("(?i)\\bLIMIT\\s+\\d+");

  private final VaultService vaultService;

  public QueryService(VaultService vaultService) {
    this.vaultService = vaultService;
  }

  /**
   * Executes the given base64-encoded SQL query using JDBC credentials retrieved from HashiCorp
   * Vault.
   *
   * @param base64Query     Base64-encoded SQL statement
   * @param credentialsName Name of the Vault secret containing JDBC credentials
   * @return List of rows as maps of column name → value
   */
  public List<Map<String, Object>> executeQuery(String base64Query, String credentialsName) {
    // Validate inputs
    if (base64Query == null || base64Query.isBlank()) {
      throw new JsonRpcException(-32602, "Invalid params: 'query' parameter is required");
    }
    if (credentialsName == null || credentialsName.isBlank()) {
      throw new JsonRpcException(-32602,
          "Invalid params: 'credentials_name' parameter is required");
    }

    // Decode the base64 query
    String sql;
    try {
      sql = new String(Base64.getDecoder().decode(base64Query));
    } catch (IllegalArgumentException e) {
      throw new JsonRpcException(-32602, "Invalid params: 'query' could not be decoded as base64");
    }

    if (sql.isBlank()) {
      throw new JsonRpcException(-32602, "Invalid params: decoded query is empty");
    }

    // Fetch credentials from Vault
    DatabaseCredentials credentials = vaultService.fetchCredentials(credentialsName);
    if (credentials == null) {
      throw new JsonRpcException(-32603,
          "Internal error: credentials '" + credentialsName + "' not found in Vault");
    }

    // Validate credential completeness — clear and fail if incomplete
    if (!credentials.isComplete()) {
      credentials.clear();
      throw new JsonRpcException(-32603, "Internal error: Vault secret '" + credentialsName
          + "' is missing required fields (url, username, password)");
    }

    // Inject LIMIT if absent
    if (!LIMIT_PATTERN.matcher(sql).find()) {
      sql = sql + " LIMIT " + MAX_ROWS;
    }

    log.info("Establishing database connection for credentials_name={}", credentialsName);

    try {
      Connection connection = DriverManager.getConnection(
          credentials.getUrl(), credentials.getUsername(), credentials.getPassword());
      log.info("Database connection established for credentials_name={}", credentialsName);
      // Clear credentials from memory immediately after acquiring the connection
      credentials.clear();

      // Execute query and stream results
      log.info("Executing query for credentials_name={}", credentialsName);
      try (connection; Statement statement = connection.createStatement()) {
        ResultSet rs = statement.executeQuery(sql);
        List<Map<String, Object>> rows = toRowList(rs);
        log.info("Query executed successfully: rows={} credentials_name={}", rows.size(),
            credentialsName);
        return rows;
      }
    } catch (SQLException e) {
      log.error("Failed during database operation: {}", e.getMessage());
      throw new JsonRpcException(-32603, "Internal error: " + e.getMessage());
    } finally {
      // Ensure credentials are always cleared, even if connection failed
      credentials.clear();
    }
  }

  private List<Map<String, Object>> toRowList(ResultSet rs) throws SQLException {
    ResultSetMetaData meta = rs.getMetaData();
    int columnCount = meta.getColumnCount();

    // Identify non-binary columns up front
    record ColInfo(int index, String name) {

    }
    List<ColInfo> columns = new ArrayList<>();
    for (int i = 1; i <= columnCount; i++) {
      int type = meta.getColumnType(i);
      if (!isBinaryType(type)) {
        columns.add(new ColInfo(i, meta.getColumnLabel(i)));
      }
    }

    List<Map<String, Object>> rows = new ArrayList<>();
    int rowCount = 0;
    while (rs.next() && rowCount < MAX_ROWS) {
      Map<String, Object> row = new LinkedHashMap<>();
      for (ColInfo col : columns) {
        row.put(col.name(), convertValue(rs, col.index(), meta.getColumnType(col.index())));
      }
      rows.add(row);
      rowCount++;
    }
    return rows;
  }

  private boolean isBinaryType(int sqlType) {
    return sqlType == Types.BLOB
        || sqlType == Types.BINARY
        || sqlType == Types.VARBINARY
        || sqlType == Types.LONGVARBINARY;
  }

  private Object convertValue(ResultSet rs, int columnIndex, int sqlType) throws SQLException {
    Object value = rs.getObject(columnIndex);
    if (rs.wasNull() || value == null) {
      return null;
    }
    // Convert date/time types to ISO-8601 strings
    return switch (value) {
      case Timestamp ts -> ts.toLocalDateTime().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
      case java.sql.Date d -> d.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE);
      case Time t -> t.toLocalTime().format(DateTimeFormatter.ISO_LOCAL_TIME);
      default -> value;
    };
  }
}
