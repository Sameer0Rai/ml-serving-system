import { useEffect, useState } from "react";
import { api, type ApiKey, type Credentials, type Tenant } from "../api";

export function TenantsPage({ credentials }: { credentials: Credentials }) {
  const [tenants, setTenants] = useState<Tenant[]>([]);
  const [expandedId, setExpandedId] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [newName, setNewName] = useState("");
  const [newTier, setNewTier] = useState("free");

  const reload = () => {
    api
      .listTenants(credentials)
      .then(setTenants)
      .catch((err) => setError(String(err)));
  };

  useEffect(reload, [credentials]);

  const onCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!newName.trim()) return;
    try {
      await api.createTenant(credentials, newName.trim(), newTier);
      setNewName("");
      reload();
    } catch (err) {
      setError(String(err));
    }
  };

  return (
    <section>
      <h2>Tenants</h2>
      {error && <p className="error">{error}</p>}

      <form className="inline-form" onSubmit={onCreate}>
        <input
          placeholder="tenant name"
          value={newName}
          onChange={(e) => setNewName(e.target.value)}
        />
        <select value={newTier} onChange={(e) => setNewTier(e.target.value)}>
          <option value="free">free</option>
          <option value="pro">pro</option>
        </select>
        <button type="submit">Create tenant</button>
      </form>

      <table>
        <thead>
          <tr>
            <th>ID</th>
            <th>Name</th>
            <th>Tier</th>
            <th>Created</th>
            <th></th>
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
        <td>{tenant.id}</td>
        <td>{tenant.name}</td>
        <td>{tenant.tier}</td>
        <td>{new Date(tenant.createdAt).toLocaleString()}</td>
        <td>
          <button onClick={onToggle}>{expanded ? "Hide keys" : "Show keys"}</button>
        </td>
      </tr>
      {expanded && (
        <tr>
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
  const [newKey, setNewKey] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const reload = () => {
    api
      .listKeys(credentials, tenantId)
      .then(setKeys)
      .catch((err) => setError(String(err)));
  };

  useEffect(reload, [tenantId, credentials]);

  const onCreate = async () => {
    try {
      const created = await api.createKey(credentials, tenantId);
      setNewKey(created.key);
      reload();
    } catch (err) {
      setError(String(err));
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
        <p className="reveal-once">
          New key (shown once, copy it now): <code>{newKey}</code>
        </p>
      )}
      <table>
        <thead>
          <tr>
            <th>ID</th>
            <th>Prefix</th>
            <th>Status</th>
            <th>Created</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          {keys.map((k) => (
            <tr key={k.id}>
              <td>{k.id}</td>
              <td>
                <code>{k.keyPrefix}...</code>
              </td>
              <td>{k.revokedAt ? "revoked" : "active"}</td>
              <td>{new Date(k.createdAt).toLocaleString()}</td>
              <td>
                {!k.revokedAt && <button onClick={() => onRevoke(k.id)}>Revoke</button>}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      <button onClick={onCreate}>Create new key</button>
    </div>
  );
}
