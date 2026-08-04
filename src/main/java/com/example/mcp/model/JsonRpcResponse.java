package com.example.mcp.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class JsonRpcResponse {

    private final String jsonrpc = "2.0";
    private List<Map<String, Object>> result;
    private JsonRpcError error;
    private Object id;

    private JsonRpcResponse() {}

    public static JsonRpcResponse success(List<Map<String, Object>> result, Object id) {
        JsonRpcResponse response = new JsonRpcResponse();
        response.result = result;
        response.id = id;
        return response;
    }

    public static JsonRpcResponse error(JsonRpcError error, Object id) {
        JsonRpcResponse response = new JsonRpcResponse();
        response.error = error;
        response.id = id;
        return response;
    }

    public String getJsonrpc() {
        return jsonrpc;
    }

    public List<Map<String, Object>> getResult() {
        return result;
    }

    public JsonRpcError getError() {
        return error;
    }

    public Object getId() {
        return id;
    }
}
