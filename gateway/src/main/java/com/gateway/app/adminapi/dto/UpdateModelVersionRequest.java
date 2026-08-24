package com.gateway.app.adminapi.dto;

/** Both fields optional -- only non-null fields are applied (a partial update). */
public record UpdateModelVersionRequest(String status, Boolean isDefault) {}
