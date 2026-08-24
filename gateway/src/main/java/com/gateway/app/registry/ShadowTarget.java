package com.gateway.app.registry;

/** A shadow-status family member -- traffic mirrors here (see ShadowTrafficService) but its response never reaches the caller. */
public record ShadowTarget(String alias, String baseUrl) {}
