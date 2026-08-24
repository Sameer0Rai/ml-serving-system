package com.gateway.app.adminapi.dto;

public record CreateModelVersionRequest(
        String alias, String family, String workerPool, Boolean isDefault, Integer weight) {

    public boolean isDefaultOrFalse() {
        return isDefault != null && isDefault;
    }

    public int weightOrDefault() {
        return weight != null ? weight : 100;
    }
}
