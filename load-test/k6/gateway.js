// Week 3 re-measure: same idea as baseline.js, but through the gateway --
// API key auth, Postgres-backed model resolution, response cache, and
// Redis-backed rate limiting all sit in front of the worker call now.
// Uses the pro-tier demo key (120000 rpm) so the rate limiter doesn't
// interfere with the throughput number; a separate burst test already
// exercises the free-tier limiter directly (see choices.md / PLAN.md).
//
// Usage:
//   k6 run --vus 20 --duration 30s load-test/k6/gateway.js

import http from "k6/http";
import { check } from "k6";

// Port 8090, not 8080 -- see choices.md (Week 5: an unrelated project's
// container already holds 8080 on this machine).
const TARGET = __ENV.TARGET || "http://localhost:8090/v1/predict";
const API_KEY = __ENV.API_KEY || "gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f401";

const SAMPLE_TEXTS = [
  "I lost my card, what do I do?",
  "Why was my transfer declined?",
  "How do I change my PIN?",
  "My card was charged twice for the same purchase.",
  "I need to top up my account with a new card.",
  "What's the exchange rate for USD to EUR?",
  "How long does a refund take to process?",
  "I want to close my account.",
];

export const options = {
  thresholds: {
    http_req_failed: ["rate<0.01"],
  },
};

export default function () {
  const text = SAMPLE_TEXTS[Math.floor(Math.random() * SAMPLE_TEXTS.length)];
  // "banking77-intent" was retired when fast-path swapped to the broader
  // CLINC150 model (see choices.md) -- kept as clinc150-intent so this
  // script stays runnable against the current registry.
  const payload = JSON.stringify({ model: "clinc150-intent", texts: [text] });
  const res = http.post(TARGET, payload, {
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${API_KEY}`,
    },
  });
  check(res, {
    "status is 200": (r) => r.status === 200,
    "has a result": (r) => JSON.parse(r.body).results.length === 1,
  });
}
