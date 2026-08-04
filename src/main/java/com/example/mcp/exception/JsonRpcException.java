package com.example.mcp.exception;

public class JsonRpcException extends RuntimeException {

    private final int code;

    public JsonRpcException(int code, String message) {
        super(message);
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
