package com.gateway.app.adminapi;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gateway.admin")
public record AdminProperties(String username, String password) {}
