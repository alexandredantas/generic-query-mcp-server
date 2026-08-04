package com.example.mcp.controller;

import com.example.mcp.exception.JsonRpcException;
import com.example.mcp.model.JsonRpcError;
import com.example.mcp.model.JsonRpcRequest;
import com.example.mcp.model.JsonRpcResponse;
import com.example.mcp.model.QueryParams;
import com.example.mcp.service.QueryService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Error;
import io.micronaut.http.annotation.Post;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

@Controller("/rpc")
public class RpcController {

    private static final Logger log = LoggerFactory.getLogger(RpcController.class);

    private final QueryService queryService;
    private final ObjectMapper objectMapper;

    @Inject
    public RpcController(QueryService queryService, ObjectMapper objectMapper) {
        this.queryService = queryService;
        this.objectMapper = objectMapper;
    }

    @Post(consumes = MediaType.APPLICATION_JSON, produces = MediaType.APPLICATION_JSON)
    @ExecuteOn(TaskExecutors.BLOCKING)
    public HttpResponse<String> handleRpc(@Body byte[] rawBody) {
        Object requestId = null;

        // Parse JSON body — return -32700 on parse failure
        JsonRpcRequest request;
        try {
            request = objectMapper.readValue(rawBody, JsonRpcRequest.class);
            requestId = request.getId();
        } catch (Exception e) {
            log.warn("Failed to parse JSON-RPC request body: {}", e.getMessage());
            return jsonResponse(JsonRpcResponse.error(
                new JsonRpcError(-32700, "Parse error: invalid JSON"),
                null
            ));
        }

        log.info("JSON-RPC request received: method={} id={}", request.getMethod(), request.getId());

        // Validate JSON-RPC version
        if (!"2.0".equals(request.getJsonrpc())) {
            return jsonResponse(JsonRpcResponse.error(
                new JsonRpcError(-32600, "Invalid Request: 'jsonrpc' must be \"2.0\""),
                requestId
            ));
        }

        // Validate method presence
        if (request.getMethod() == null || request.getMethod().isBlank()) {
            return jsonResponse(JsonRpcResponse.error(
                new JsonRpcError(-32600, "Invalid Request: missing required field 'method'"),
                requestId
            ));
        }

        // Route to known methods
        if (!"query".equals(request.getMethod())) {
            return jsonResponse(JsonRpcResponse.error(
                new JsonRpcError(-32601, "Method not found: '" + request.getMethod() + "'"),
                requestId
            ));
        }

        // Parse params for method="query"
        QueryParams params;
        try {
            if (request.getParams() == null || request.getParams().isNull()) {
                return jsonResponse(JsonRpcResponse.error(
                    new JsonRpcError(-32602, "Invalid params: 'params' object is required"),
                    requestId
                ));
            }
            params = objectMapper.treeToValue(request.getParams(), QueryParams.class);
        } catch (JsonProcessingException e) {
            return jsonResponse(JsonRpcResponse.error(
                new JsonRpcError(-32602, "Invalid params: could not parse params object"),
                requestId
            ));
        }

        // Execute query
        try {
            List<Map<String, Object>> rows = queryService.executeQuery(params.getQuery(), params.getCredentialsName());
            return jsonResponse(JsonRpcResponse.success(rows, requestId));
        } catch (JsonRpcException e) {
            log.error("JSON-RPC error {}: {}", e.getCode(), e.getMessage());
            return jsonResponse(JsonRpcResponse.error(
                new JsonRpcError(e.getCode(), e.getMessage()),
                requestId
            ));
        }
    }

    @Error(global = true)
    public HttpResponse<String> handleUnexpectedError(HttpRequest<?> request, Throwable e) {
        log.error("Unexpected error processing request: {}", e.getMessage(), e);
        return jsonResponse(JsonRpcResponse.error(
            new JsonRpcError(-32603, "Internal error"),
            null
        ));
    }

    private HttpResponse<String> jsonResponse(JsonRpcResponse response) {
        try {
            String json = objectMapper.writeValueAsString(response);
            return HttpResponse.ok(json).contentType(MediaType.APPLICATION_JSON);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize response: {}", e.getMessage());
            return HttpResponse.serverError("{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32603,\"message\":\"Internal error\"},\"id\":null}");
        }
    }
}
