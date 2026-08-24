package com.gateway.app.entity;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

@Table("tenants")
public record Tenant(@Id Long id, String name, String tier, Instant createdAt) {}
