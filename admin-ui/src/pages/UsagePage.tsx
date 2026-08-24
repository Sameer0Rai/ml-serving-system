import { useEffect, useState } from "react";
import { api, type Credentials, type UsageSummary } from "../api";

function pct(value: number): string {
  return `${(value * 100).toFixed(1)}%`;
}

export function UsagePage({ credentials }: { credentials: Credentials }) {
  const [rows, setRows] = useState<UsageSummary[]>([]);
  const [error, setError] = useState<string | null>(null);

  const reload = () => {
    api
      .usage(credentials)
      .then(setRows)
      .catch((err) => setError(String(err)));
  };

  useEffect(reload, [credentials]);

  return (
    <section>
      <h2>Usage</h2>
      {error && <p className="error">{error}</p>}
      <p className="hint">
        Aggregated from request_logs. Refresh to pick up recent activity.
      </p>
      <button onClick={reload}>Refresh</button>
      <table>
        <thead>
          <tr>
            <th>Tenant</th>
            <th>Total requests</th>
            <th>Avg latency</th>
            <th>Cache hit rate</th>
            <th>Error rate</th>
            <th>Degraded rate</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.tenantId}>
              <td>{r.tenantName}</td>
              <td>{r.totalRequests.toLocaleString()}</td>
              <td>{r.avgLatencyMs.toFixed(1)} ms</td>
              <td>{pct(r.cacheHitRate)}</td>
              <td>{pct(r.errorRate)}</td>
              <td>{pct(r.degradedRate)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}
