package com.gateway.app.proxy;

public class WorkerUnavailableException extends RuntimeException {
    public WorkerUnavailableException(String message) {
        super(message);
    }
}
