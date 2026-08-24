package com.gateway.app.dto;

/** Mirrors workers/slow-path/app/schemas.py:TokenChunk (the worker's SSE token-event shape). */
public record TokenChunk(String token, int index) {}
