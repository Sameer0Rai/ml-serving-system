import { useEffect, useRef, useState } from "react";
import { api, type ApiKey, type Credentials, type Tenant } from "../api";
import { EmptyState, Pill, Skeleton, TierPill, formatTimestamp } from "../ui";

export function TenantsPage({ credentials }: { credentials: Credentials }) {
  const [tenants, setTenants] = useState<Tenant[]>([]);
  const [loading, setLoading] = useState(true);
  const [expandedId, setExpandedId] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const [newName, setNewName] = useState("");
  const [newTier, setNewTier] = useState("free");
  const nameInput = useRef<HTMLInputElement>(null);

  const reload = () => {
    api
      .listTenants(credentials)
      .then((rows) => {
        setTenants(rows);
        setError(null);
      })
      .catch((err) => setError(String(err)))
      .finally(() => setLoading(false));
  };

  useEffect(reload, [credentials]);

  const openForm = () => {
    setCreating(true);
    requestAnimationFrame(() => nameInput.current?.focus());
  };

  const onCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!newName.trim()) return;
    try {
      await api.createTenant(credentials, newName.trim(), newTier);
      setNewName("");
      setCreating(false);
      reload();
    } catch (err) {
      setError(String(err));
    }
  };

  return (
    <section>
      <div className="page-head">
        <div className="titles">
          <h1>Tenants</h1>
          <p className="hint">
            A tenant&apos;s tier selects its token-bucket rate limit and its weight in
            the fair queue — it is not just a label.
          </p>
        </div>
        <div className="actions">
          {creating ? (
            <button onClick={() => setCreating(false)}>Cancel</button>
          ) : (
            <button className="btn-primary" onClick={openForm}>
              New tenant
            </button>
          )}
        </div>
      </div>

      {error && <p className="error">{error}</p>}

      {creating && (
        <div className="card">
          <div className="form-title">Create tenant</div>
          <form className="inline-form" onSubmit={onCreate}>
            <input
              ref={nameInput}
              className="grow"
              placeholder="tenant name"
              value={newName}
              onChange={(e) => setNewName(e.target.value)}
            />
            <select value={newTier} onChange={(e) => setNewTier(e.target.value)}>
              <option value="free">free</option>
              <option value="pro">pro</option>
            </select>
            <button type="submit" className="btn-primary">
              Create tenant
            </button>
          </form>
        </div>
      )}

      <div className="card">
        <table>
          <thead>
            <tr>
              <th style={{ width: 56 }}>ID</th>
              <th>Name</th>
              <th style={{ width: 90 }}>Tier</th>
              <th style={{ width: 190 }}>Created</th>
              <th style={{ width: 130 }} />
            </tr>
          </thead>
          <tbody>
            {tenants.map((t) => (
              <TenantRow
                key={t.id}
                tenant={t}
                credentials={credentials}
                expanded={expandedId === t.id}
                onToggle={() => setExpandedId(expandedId === t.id ? null : t.id)}
              />
            ))}
          </tbody>
        </table>
        {loading && <Skeleton />}
        {!loading && tenants.length === 0 && (
          <EmptyState>
            <p>No tenants yet. Every API key belongs to one, so start here.</p>
            <button className="btn-primary" onClick={openForm}>
              New tenant
            </button>
          </EmptyState>
        )}
      </div>
    </section>
  );
}

function TenantRow({
  tenant,
  credentials,
  expanded,
  onToggle,
}: {
  tenant: Tenant;
  credentials: Credentials;
  expanded: boolean;
  onToggle: () => void;
}) {
  return (
    <>
      <tr>
        <td className="mono dim">{tenant.id}</td>
        <td className="mono" style={{ color: "var(--text-h)" }}>
          {tenant.name}
        </td>
        <td>
          <TierPill tier={tenant.tier} />
        </td>
        <td className="mono dim">{formatTimestamp(tenant.createdAt)}</td>
        <td className="actions">
          <button className="btn-sm" onClick={onToggle}>
            {expanded ? "Hide keys" : "Show keys"}
          </button>
        </td>
      </tr>
      {expanded && (
        <tr className="keys-row">
          <td colSpan={5}>
            <ApiKeysPanel tenantId={tenant.id} credentials={credentials} />
          </td>
        </tr>
      )}
    </>
  );
}

function ApiKeysPanel({ tenantId, credentials }: { tenantId: number; credentials: Credentials }) {
  const [keys, setKeys] = useState<ApiKey[]>([]);
  const [loading, setLoading] = useState(true);
  const [newKey, setNewKey] = useState<string | null>(null);
  const [copied, setCopied] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const reload = () => {
    api
      .listKeys(credentials, tenantId)
      .then((rows) => {
        setKeys(rows);
        setError(null);
      })
      .catch((err) => setError(String(err)))
      .finally(() => setLoading(false));
  };

  useEffect(reload, [tenantId, credentials]);

  const onCreate = async () => {
    try {
      const created = await api.createKey(credentials, tenantId);
      setNewKey(created.key);
      setCopied(false);
      reload();
    } catch (err) {
      setError(String(err));
    }
  };

  const onCopy = async () => {
    if (!newKey) return;
    try {
      await navigator.clipboard.writeText(newKey);
      setCopied(true);
    } catch {
      // Clipboard access can be denied; the key is on screen either way.
      setCopied(false);
    }
  };

  const onRevoke = async (keyId: number) => {
    try {
      await api.revokeKey(credentials, keyId);
      reload();
    } catch (err) {
      setError(String(err));
    }
  };

  return (
    <div className="keys-panel">
      {error && <p className="error">{error}</p>}
      {newKey && (
        <div className="reveal-once">
          <div className="body">
            <div className="label">New key — shown once, copy it now</div>
            <div className="key">{newKey}</div>
          </div>
          <button className="btn-sm" onClick={onCopy}>
            {copied ? "Copied" : "Copy"}
          </button>
        </div>
      )}

      <table>
        <thead>
          <tr>
            <th style={{ width: 56 }}>ID</th>
            <th style={{ width: 200 }}>Prefix</th>
            <th style={{ width: 110 }}>Status</th>
            <th>Created</th>
            <th style={{ width: 110 }} />
          </tr>
        </thead>
        <tbody>
          {keys.map((k) => (
            <tr key={k.id}>
              <td className="mono dim">{k.id}</td>
              <td className="mono">{k.keyPrefix}…</td>
              <td>
                {k.revokedAt ? (
                  <Pill tone="err">revoked</Pill>
                ) : (
                  <Pill tone="ok" dot>
                    active
                  </Pill>
                )}
              </td>
              <td className="mono dim">{formatTimestamp(k.createdAt)}</td>
              <td className="actions">
                {k.revokedAt ? (
                  <span className="dim">—</span>
                ) : (
                  <button className="btn-sm btn-danger" onClick={() => onRevoke(k.id)}>
                    Revoke
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {loading && <Skeleton rows={2} />}
      {!loading && keys.length === 0 && (
        <p className="hint" style={{ margin: "12px 0" }}>
          This tenant has no keys — it cannot call the gateway until it has one.
        </p>
      )}

      <div className="panel-foot">
        <p>
          Keys are stored as a SHA-256 hash. The prefix is the only part the gateway
          keeps in the clear, and it exists to narrow the lookup — not to authenticate.
        </p>
        <button className="btn-sm" onClick={onCreate}>
          Create new key
        </button>
      </div>
    </div>
  );
}
