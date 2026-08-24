-- fast-path swapped from the single-domain Banking77 classifier to
-- CLINC150 (150 intents across 10 domains, plus an explicit out-of-scope
-- class) -- see choices.md for why. The worker process only ever loads one
-- model at a time, so leaving banking77-intent-v1 registered would let
-- callers resolve it successfully and get back a real response that
-- silently isn't a banking77 classification at all (model_version would
-- read "clinc150-minilm-onnx-int8"). Retiring it here means a caller still
-- asking for "banking77-intent" gets an honest 404 instead.
--
-- Runs automatically on first container start via docker-entrypoint-initdb.d
-- -- but ONLY against a fresh pgdata volume, same as 002_slow_path.sql. An
-- already-initialized dev volume needs these two statements applied by hand.

DELETE FROM model_versions WHERE alias = 'banking77-intent-v1';

INSERT INTO model_versions (alias, family, worker_pool, is_default)
VALUES ('clinc150-intent-v1', 'clinc150-intent', 'fast-path', true);
