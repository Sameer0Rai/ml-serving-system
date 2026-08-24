-- Demo data for A/B splits and shadow mode (ModelResolver, ABSplitSelector,
-- ShadowTrafficService -- see choices.md). All three rows point at the same
-- real fast-path worker_pool/model files -- there's only one actually
-- trained checkpoint, so this proves the *routing* logic (weighted, sticky
-- selection; shadow traffic mirrored and never served) rather than a real
-- model-quality comparison, which would need a second genuinely different
-- checkpoint to be meaningful.
--
-- Runs automatically on first container start via docker-entrypoint-initdb.d
-- -- but ONLY against a fresh pgdata volume, same as prior migrations. An
-- already-initialized dev volume needs this applied by hand.

UPDATE model_versions SET weight = 80 WHERE alias = 'clinc150-intent-v1';

INSERT INTO model_versions (alias, family, worker_pool, status, is_default, weight)
VALUES ('clinc150-intent-v2', 'clinc150-intent', 'fast-path', 'active', false, 20);

INSERT INTO model_versions (alias, family, worker_pool, status, is_default, weight)
VALUES ('clinc150-intent-candidate', 'clinc150-intent', 'fast-path', 'shadow', false, 0);
