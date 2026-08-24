import { useEffect, useState } from "react";
import { api, type Credentials, type ModelVersion } from "../api";

export function ModelVersionsPage({ credentials }: { credentials: Credentials }) {
  const [versions, setVersions] = useState<ModelVersion[]>([]);
  const [error, setError] = useState<string | null>(null);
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
      .then(setVersions)
      .catch((err) => setError(String(err)));
  };

  useEffect(reload, [credentials]);

  const onCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!form.alias.trim() || !form.family.trim()) return;
    try {
      await api.createModelVersion(credentials, form);
      setForm({ alias: "", family: "", workerPool: "fast-path", isDefault: false, weight: 100 });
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

  return (
    <section>
      <h2>Model versions</h2>
      {error && <p className="error">{error}</p>}

      <form className="inline-form" onSubmit={onCreate}>
        <input
          placeholder="alias (e.g. clinc150-intent-v2)"
          value={form.alias}
          onChange={(e) => setForm({ ...form, alias: e.target.value })}
        />
        <input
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
        <label>
          <input
            type="checkbox"
            checked={form.isDefault}
            onChange={(e) => setForm({ ...form, isDefault: e.target.checked })}
          />
          default
        </label>
        <button type="submit">Register version</button>
      </form>

      <table>
        <thead>
          <tr>
            <th>Alias</th>
            <th>Family</th>
            <th>Pool</th>
            <th>Status</th>
            <th>Default</th>
            <th>Weight</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          {versions.map((v) => (
            <tr key={v.id}>
              <td>{v.alias}</td>
              <td>{v.family}</td>
              <td>{v.workerPool}</td>
              <td>{v.status}</td>
              <td>{v.isDefault ? "yes" : ""}</td>
              <td>{v.weight}</td>
              <td>
                {!v.isDefault && <button onClick={() => onSetDefault(v.id)}>Make default</button>}
                <button onClick={() => onToggleStatus(v)}>
                  {v.status === "active" ? "Deactivate" : "Activate"}
                </button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}
