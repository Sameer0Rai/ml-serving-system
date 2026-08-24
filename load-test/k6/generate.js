// Week 5 load test for the SSE /v1/generate endpoint. Plain k6 http.post
// (not an SSE-aware client) -- k6's core distribution has no built-in SSE
// module, and this project doesn't need per-token timing from k6 itself:
// per-token incremental delivery was already verified by hand with
// `curl -N` (see load-test/results/week5-chaos.md and choices.md). What
// this script measures is what k6 is good at -- throughput, total request
// latency (time to the final SSE event), and error rate under concurrent
// load -- by waiting for the whole stream to close, same as any other
// chunked HTTP response.
//
// Usage:
//   k6 run --vus 5 --duration 30s load-test/k6/generate.js
//
// Kept to a handful of VUs by default: slow-path has no cross-request
// batching (fair-queue concurrency cap of 1) and admission control sheds
// past N=8 queued-or-in-flight requests -- a 20-VU burst here is a
// shedding test, not a throughput test (see the admission-control section
// of week5-chaos.md for that).
//
// FIXED (Week 6, see choices.md "RESOLVED: the SSE terminating-chunk bug"):
// k6's http module is a strict HTTP/1.1 client, and used to report request
// failures ("unexpected EOF") against every 200 response here even though
// the SSE payload was complete -- root cause was an ApiKeyAuthFilter
// reactive-composition bug, not an R2DBC/Netty interaction. http_req_failed
// is trustworthy again as of the fix.

import http from "k6/http";
import { check } from "k6";

const TARGET = __ENV.TARGET || "http://localhost:8090/v1/generate";
const API_KEY = __ENV.API_KEY || "gw_demo_5f8a3c1e9b2d4f60a17c8e93b5d2f401";

const SAMPLE_PROMPTS = [
  "Summarize what a token bucket rate limiter does in one sentence.",
  "Say hello in three different languages.",
  "What is the capital of France?",
  "Explain dynamic batching in one sentence.",
];

export const options = {
  thresholds: {
    http_req_failed: ["rate<0.05"],
  },
};

export default function () {
  const prompt = SAMPLE_PROMPTS[Math.floor(Math.random() * SAMPLE_PROMPTS.length)];
  const payload = JSON.stringify({ model: "qwen2.5-0.5b-instruct", prompt, max_tokens: 24 });
  const res = http.post(TARGET, payload, {
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${API_KEY}`,
    },
  });
  check(res, {
    "status is 200 or 429": (r) => r.status === 200 || r.status === 429,
    "200 response contains a done event": (r) =>
      r.status !== 200 || r.body.includes('"done":true') || r.body.includes('"done": true'),
  });
}
