-- Week 2 schema: tenants, API keys, model registry, request logs.
-- Runs automatically on first container start via
-- /docker-entrypoint-initdb.d (only fires against a fresh pgdata volume).

CREATE TABLE tenants (
    id BIGSERIAL PRIMARY KEY,
    name TEXT NOT NULL UNIQUE,
    tier TEXT NOT NULL DEFAULT 'free',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- API keys are never stored in plaintext. key_prefix is a short, indexed,
-- non-secret slice of the key used to narrow the lookup to (usually) one
-- row; key_hash is the SHA-256 of the full key, compared after lookup.
CREATE TABLE api_keys (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL REFERENCES tenants(id),
    key_prefix TEXT NOT NULL,
    key_hash TEXT NOT NULL,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_api_keys_prefix ON api_keys (key_prefix);

-- Model registry. `alias` is what callers can pin to directly
-- (e.g. "banking77-intent-v1"); `family` groups versions of the same model
-- (e.g. "banking77-intent") so a caller can omit the version and get
-- whichever family member has is_default = true. `worker_pool` is a
-- logical name (not a URL) resolved against the gateway's own
-- `gateway.worker-pools` config, so the registry doesn't hardcode
-- deployment-specific hostnames. `weight` and `status` are unused by
-- routing today but exist so A/B splits and shadow mode (Week 5+) don't
-- need a schema migration to land.
CREATE TABLE model_versions (
    id BIGSERIAL PRIMARY KEY,
    alias TEXT NOT NULL UNIQUE,
    family TEXT NOT NULL,
    worker_pool TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'active',
    is_default BOOLEAN NOT NULL DEFAULT false,
    weight INT NOT NULL DEFAULT 100,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX idx_model_versions_family_default
    ON model_versions (family) WHERE is_default;

-- Metering. Written asynchronously by the gateway after each proxied
-- request completes; never blocks the response.
CREATE TABLE request_logs (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL REFERENCES tenants(id),
    api_key_id BIGINT NOT NULL REFERENCES api_keys(id),
    requested_model TEXT NOT NULL,
    resolved_alias TEXT,
    status_code INT NOT NULL,
    latency_ms DOUBLE PRECISION NOT NULL,
    cache_hit BOOLEAN NOT NULL DEFAULT false,
    error_message TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_request_logs_tenant ON request_logs (tenant_id, created_at);

-- --- Dev/demo seed data -----------------------------------------------
-- NOT for production. Demo API key plaintext is "gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f401"
-- (prefix "gw_demo_5f8a", sha256 below) -- keep this in sync with
-- choices.md if it ever changes.

INSERT INTO tenants (name, tier) VALUES ('acme-demo', 'pro');

INSERT INTO api_keys (tenant_id, key_prefix, key_hash)
VALUES (
    (SELECT id FROM tenants WHERE name = 'acme-demo'),
    'gw_demo_5f8a',
    'a31b12f8755353b0169f43d0ac06b651fd33648921c9e9d9c51bf4460b9c2671'
);

-- Second demo tenant on the 'free' tier (low rpm), purely so the token
-- bucket's enforcement can be exercised without changing acme-demo's tier
-- back and forth. Plaintext key: "gw_free_9c2a7e14b6d0f3a58c1e4b90d7a2f635"
-- (prefix "gw_free_9c2a").
INSERT INTO tenants (name, tier) VALUES ('acme-free-demo', 'free');

INSERT INTO api_keys (tenant_id, key_prefix, key_hash)
VALUES (
    (SELECT id FROM tenants WHERE name = 'acme-free-demo'),
    'gw_free_9c2a',
    '8471d3d61740a16d4c9a387f861ce1c502fa8c737ea0a5278c21ef7f1c8c6425'
);

INSERT INTO model_versions (alias, family, worker_pool, is_default)
VALUES ('banking77-intent-v1', 'banking77-intent', 'fast-path', true);
