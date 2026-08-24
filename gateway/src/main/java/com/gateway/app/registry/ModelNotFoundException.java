package com.gateway.app.registry;

public class ModelNotFoundException extends RuntimeException {
    public ModelNotFoundException(String requestedModel) {
        super("no model registered for '" + requestedModel + "'");
    }
}
