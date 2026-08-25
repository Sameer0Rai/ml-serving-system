import { useEffect, useState } from "react";
import { api, type Credentials, type ModelVersion } from "../api";
import { EmptyState, Pill, Skeleton, StatusPill } from "../ui";

/** Everything routing does with a family, in one card: who serves it, in
 *  what proportion, and what is being mirrored alongside. */
function TrafficSplit({ family, versions }: { family: string; versions: ModelVersion[] }) {
  const routable = versions.filter((v) => v.status === "active" && v.weight > 0);
  const shadows = versions.filter((v) => v.status === "shadow");
  const totalWeight = routable.reduce((sum, v) => sum + v.weight, 0);
  const defaultAlias = versions.find((v) => v.isDefault)?.alias;

  return (
    <div className="card split-card">
      <div className="split-head">
        <div className="family">
          <div className="field-label">family</div>
          <div className="family-name">{family}</div>
        </div>
        <div className="facts">
          <div>{defaultAlias ? `default → ${defaultAlias}` : "no default set"}</div>
          <div>sticky by tenant hash</div>
        </div>
      </div>

      {totalWeight > 0 ? (
        <div className="split-bar">
          {routable.map((v, i) => {
            const share = Math.round((v.weight / totalWeight) * 100);
            return (
              <div
                key={v.id}
                className={i === 0 ? "seg" : "seg seg--alt"}
                style={{ width: `${(v.weight / totalWeight) * 100}%` }}
                title={`${v.alias} · weight ${v.weight}`}
              >
                {share >= 12 ? `${v.alias} · ${share}%` : `${share}%`}
              </div>
            );
          })}
        </div>
      ) : (
        <p className="split-empty">
          No active version with a non-zero weight — requests for this family resolve to
          nothing and return 404.
        </p>
      )}

      {shadows.map((v) => (
        <div key={v.id} className="shadow-chip">
          shadow → {v.alias} · mirrored, response discarded
        </div>
      ))}
    </div>
  );
}

export function ModelVersionsPage({ credentials }: { credentials: Credentials }) {
  const [versions, setVersions] = useState<ModelVersion[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [registering, setRegistering] = useState(false);
  const [form, setForm] = useState({
    alias: "",
    family: "",
    workerPool: "fast-path",
    isDefault: false,
    weight: 100,
  });

  const reload = () => {
    api
      .listModelVersions(credentials)
      .then((rows) => {
        setVersions(rows);
        setError(null);
      })
      .catch((err) => setError(String(err)))
      .finally(() => setLoading(false));
  };

  useEffect(reload, [credentials]);

  const onCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!form.alias.trim() || !form.family.trim()) return;
    try {
      await api.createModelVersion(credentials, form);
      setForm({ alias: "", family: "", workerPool: "fast-path", isDefault: false, weight: 100 });
      setRegistering(false);
      reload();
    } catch (err) {
      setError(String(err));
    }
  };

  const onSetDefault = async (id: number) => {
    try {
      await api.updateModelVersion(credentials, id, { isDefault: true });
      reload();
    } catch (err) {
      setError(String(err));
    }
  };

  const onToggleStatus = async (v: ModelVersion) => {
    try {
      await api.updateModelVersion(credentials, v.id, {
        status: v.status === "active" ? "inactive" : "active",
      });
      reload();
    } catch (err) {
      setError(String(err));
    }
  };

  // Families in the order they first appear, so the list is stable across reloads.
  const families = versions.reduce<string[]>(
    (acc, v) => (acc.includes(v.family) ? acc : [...acc, v.family]),
    [],
  );

  return (
    <section>
      <div className="page-head">
        <div className="titles">
          <h1>Model versions</h1>
          <p className="hint">
            Weighted A/B routing is sticky per tenant — a stable hash keeps the same
            tenant on the same version across requests.
          </p>
        </div>
        <div className="actions">
          {registering ? (
            <button onClick={() => setRegistering(false)}>Cancel</button>
          ) : (
            <button className="btn-primary" onClick={() => setRegistering(true)}>
              Register version
            </button>
          )}
        </div>
      </div>

      {error && <p className="error">{error}</p>}

      {registering && (
        <div className="card" style={{ marginBottom: 16 }}>
          <div className="form-title">Register version</div>
          <form className="inline-form" onSubmit={onCreate}>
            <input
              className="grow"
              placeholder="alias (e.g. clinc150-intent-v2)"
              value={form.alias}
              onChange={(e) => setForm({ ...form, alias: e.target.value })}
            />
            <input
              className="grow"
              placeholder="family (e.g. clinc150-intent)"
              value={form.family}
              onChange={(e) => setForm({ ...form, family: e.target.value })}
            />
            <select
              value={form.workerPool}
              onChange={(e) => setForm({ ...form, workerPool: e.target.value })}
            >
              <option value="fast-path">fast-path</option>
              <option value="slow-path">slow-path</option>
            </select>
            <input
              type="number"
              min={0}
              max={100}
              style={{ width: 90 }}
              value={form.weight}
              onChange={(e) => setForm({ ...form, weight: Number(e.target.value) })}
              aria-label="weight"
            />
            <label>
              <input
                type="checkbox"
                checked={form.isDefault}
                onChange={(e) => setForm({ ...form, isDefault: e.target.checked })}
              />
              default
            </label>
            <button type="submit" className="btn-primary">
              Register
            </button>
          </form>
        </div>
      )}

      {families.map((family) => (
        <TrafficSplit
          key={family}
          family={family}
          versions={versions.filter((v) => v.family === family)}
        />
      ))}

      <div className="card">
        <table>
          <thead>
            <tr>
              <th>Alias</th>
              <th>Family</th>
              <th style={{ width: 110 }}>Pool</th>
              <th style={{ width: 100 }}>Status</th>
              <th style={{ width: 90 }}>Default</th>
              <th className="num" style={{ width: 80 }}>
                Weight
              </th>
              <th style={{ width: 210 }} />
            </tr>
          </thead>
          <tbody>
            {versions.map((v) => (
              <tr key={v.id} style={v.status === "inactive" ? { opacity: 0.55 } : undefined}>
                <td className="mono" style={{ color: "var(--text-h)" }}>
                  {v.alias}
                </td>
                <td className="mono dim">{v.family}</td>
                <td>
                  <Pill>{v.workerPool}</Pill>
                </td>
                <td>
                  <StatusPill status={v.status} />
                </td>
                <td>{v.isDefault && <Pill tone="accent">default</Pill>}</td>
                <td className="num">{v.weight}</td>
                <td className="actions">
                  {!v.isDefault && (
                    <button className="btn-sm" onClick={() => onSetDefault(v.id)}>
                      Make default
                    </button>
                  )}
                  <button className="btn-sm" onClick={() => onToggleStatus(v)}>
                    {v.status === "active" ? "Deactivate" : "Activate"}
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        {loading && <Skeleton />}
        {!loading && versions.length === 0 && (
          <EmptyState>
            <p>
              No model versions registered. The gateway resolves every request against
              this registry, so it will 404 until one exists.
            </p>
            <button className="btn-primary" onClick={() => setRegistering(true)}>
              Register version
            </button>
          </EmptyState>
        )}
      </div>

      <div className="card note" style={{ marginTop: 16 }}>
        <p style={{ margin: 0 }}>
          <strong>Weight</strong> only splits traffic among <em>active</em> versions of a
          family. A <strong>shadow</strong> version is never served: it is mirrored
          fire-and-forget for offline comparison, and its failures cannot touch the
          primary response.
        </p>
      </div>
    </section>
  );
}
