import { useEffect, useState } from "react";
import { api, type Credentials, type Tenant, type UsageSummary } from "../api";
import { EmptyState, MicroBar, Skeleton, TierPill, pct } from "../ui";

/** Per-tenant rates are averages over that tenant's own traffic, so the
 *  fleet-wide figure has to be weighted by request count -- averaging the
 *  averages would let a tenant with 12 requests move the headline number
 *  as much as one with 12,000. */
function weighted(rows: UsageSummary[], pick: (r: UsageSummary) => number): number | null {
  const total = rows.reduce((sum, r) => sum + r.totalRequests, 0);
  if (total === 0) return null;
  return rows.reduce((sum, r) => sum + pick(r) * r.totalRequests, 0) / total;
}

function Tile({ label, value, sub }: { label: string; value: string; sub: string }) {
  return (
    <div className="card tile">
      <div className="label">{label}</div>
      <div className="value">{value}</div>
      <div className="sub">{sub}</div>
    </div>
  );
}

export function UsagePage({ credentials }: { credentials: Credentials }) {
  const [rows, setRows] = useState<UsageSummary[]>([]);
  const [tiers, setTiers] = useState<Record<number, string>>({});
  const [loading, setLoading] = useState(true);
  const [updatedAt, setUpdatedAt] = useState<Date | null>(null);
  const [error, setError] = useState<string | null>(null);

  const reload = () => {
    Promise.all([api.usage(credentials), api.listTenants(credentials)])
      .then(([usage, tenants]: [UsageSummary[], Tenant[]]) => {
        setRows(usage);
        setTiers(Object.fromEntries(tenants.map((t) => [t.id, t.tier])));
        setUpdatedAt(new Date());
        setError(null);
      })
      .catch((err) => setError(String(err)))
      .finally(() => setLoading(false));
  };

  useEffect(reload, [credentials]);

  const totalRequests = rows.reduce((sum, r) => sum + r.totalRequests, 0);
  const avgLatency = weighted(rows, (r) => r.avgLatencyMs);
  const cacheHitRate = weighted(rows, (r) => r.cacheHitRate);
  const errorRate = weighted(rows, (r) => r.errorRate);

  return (
    <section>
      <div className="page-head">
        <div className="titles">
          <h1>Usage</h1>
          <p className="hint">
            Aggregated from <code>request_logs</code>, written asynchronously after each
            request completes — metering never sits on the hot path.
          </p>
        </div>
        <div className="actions">
          {updatedAt && (
            <span className="mono dim">updated {updatedAt.toLocaleTimeString()}</span>
          )}
          <button onClick={reload}>Refresh</button>
        </div>
      </div>

      {error && <p className="error">{error}</p>}

      <div className="tiles">
        <Tile
          label="Total requests"
          value={totalRequests.toLocaleString()}
          sub="all tenants, all time"
        />
        <Tile
          label="Avg latency"
          value={avgLatency === null ? "—" : `${avgLatency.toFixed(1)} ms`}
          sub="request-weighted, both pools"
        />
        <Tile
          label="Cache hit rate"
          value={cacheHitRate === null ? "—" : pct(cacheHitRate)}
          sub="/v1/predict only"
        />
        <Tile
          label="Error rate"
          value={errorRate === null ? "—" : pct(errorRate)}
          sub={
            errorRate === null
              ? "no traffic yet"
              : `${Math.round(errorRate * totalRequests).toLocaleString()} non-2xx`
          }
        />
      </div>

      <div className="card">
        <table>
          <thead>
            <tr>
              <th>Tenant</th>
              <th className="num">Total requests</th>
              <th className="num">Avg latency</th>
              <th className="num">Cache hit rate</th>
              <th className="num">Error rate</th>
              <th className="num">Degraded rate</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.tenantId}>
                <td>
                  <span className="mono" style={{ color: "var(--text-h)", marginRight: 8 }}>
                    {r.tenantName}
                  </span>
                  {tiers[r.tenantId] && <TierPill tier={tiers[r.tenantId]} />}
                </td>
                <td className="num">{r.totalRequests.toLocaleString()}</td>
                <td className="num">{r.avgLatencyMs.toFixed(1)} ms</td>
                <td className="num">
                  {pct(r.cacheHitRate)}
                  <MicroBar value={r.cacheHitRate} />
                </td>
                <td className="num">
                  {pct(r.errorRate)}
                  <MicroBar value={r.errorRate} tone="err" />
                </td>
                <td className="num">
                  {pct(r.degradedRate)}
                  <MicroBar value={r.degradedRate} tone="warn" />
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {loading && <Skeleton />}
        {!loading && rows.length === 0 && (
          <EmptyState>
            <p>
              No metered requests yet. Send one through <code>/v1/predict</code> with a
              tenant key and it will show up here.
            </p>
          </EmptyState>
        )}
      </div>

      <div className="card note" style={{ marginTop: 16 }}>
        <p style={{ margin: 0 }}>
          <strong>Degraded</strong> is a soft-failed success: the circuit breaker was
          open, so a canned response was served at HTTP 200 instead of an error — which
          is why it is counted separately from the error rate rather than folded into it.
          These are lifetime totals; per-minute rates and latency histograms come from
          the Prometheus scrape and the provisioned Grafana dashboard, not from this API.
        </p>
      </div>
    </section>
  );
}
