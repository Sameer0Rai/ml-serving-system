// Week 1 baseline load test: no batching, no gateway in front, one worker,
// one text per request. Run this against workers/fast-path directly to get
// the "before" numbers that the Week 4 batching sweep will be compared to.
//
// Usage:
//   k6 run --vus 20 --duration 30s load-test/k6/baseline.js
//   TARGET=http://localhost:8001/v1/classify k6 run load-test/k6/baseline.js

import http from "k6/http";
import { check } from "k6";

const TARGET = __ENV.TARGET || "http://localhost:8001/v1/classify";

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
    http_req_duration: ["p(95)<500"],
  },
};

export default function () {
  const text = SAMPLE_TEXTS[Math.floor(Math.random() * SAMPLE_TEXTS.length)];
  const payload = JSON.stringify({ texts: [text] });
  const res = http.post(TARGET, payload, {
    headers: { "Content-Type": "application/json" },
  });
  check(res, {
    "status is 200": (r) => r.status === 200,
    "has a result": (r) => JSON.parse(r.body).results.length === 1,
  });
}
