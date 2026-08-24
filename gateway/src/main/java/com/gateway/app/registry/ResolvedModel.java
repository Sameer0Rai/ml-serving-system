package com.gateway.app.registry;

import java.util.List;

public record ResolvedModel(String alias, String workerPool, String baseUrl, List<ShadowTarget> shadows) {}
