-- Week 5: register the slow-path LLM in the model registry, and add a
-- metering column for the graceful-degradation path.
--
-- Runs automatically on first container start via docker-entrypoint-initdb.d
-- -- but ONLY against a fresh pgdata volume, same as 001_schema.sql. An
-- already-initialized dev volume needs `docker compose down -v` + up again,
-- or these two statements applied by hand.

INSERT INTO model_versions (alias, family, worker_pool, is_default)
VALUES ('qwen2.5-0.5b-instruct-v1', 'qwen2.5-0.5b-instruct', 'slow-path', true);

-- Distinguishes a soft-degraded 200 (circuit breaker open, canned fallback
-- returned instead of a live generation) from a normal successful request,
-- without string-sniffing error_message.
ALTER TABLE request_logs ADD COLUMN degraded BOOLEAN NOT NULL DEFAULT false;
