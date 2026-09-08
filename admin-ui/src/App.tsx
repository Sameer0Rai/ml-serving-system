import { useEffect, useState } from "react";
import "./App.css";
import {
  api,
  ApiError,
  gatewayLabel,
  onReachabilityChange,
  type Credentials,
  type Reachability,
} from "./api";
import { TenantsPage } from "./pages/TenantsPage";
import { ModelVersionsPage } from "./pages/ModelVersionsPage";
import { UsagePage } from "./pages/UsagePage";

type Tab = "tenants" | "models" | "usage";

const TABS: { id: Tab; label: string }[] = [
  { id: "tenants", label: "Tenants & keys" },
  { id: "models", label: "Model versions" },
  { id: "usage", label: "Usage" },
];

function Brand() {
  return (
    <span className="brand">
      <span className="mark" aria-hidden="true">
        <i />
        <i />
        <i />
        <i />
      </span>
      ML Serving Gateway
    </span>
  );
}

function LoginForm({ onLogin }: { onLogin: (c: Credentials) => void }) {
  const [username, setUsername] = useState("admin");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [checking, setChecking] = useState(false);

  const onSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setChecking(true);
    setError(null);
    const credentials = { username, password };
    try {
      // listTenants is the cheapest real call to confirm the credentials work.
      await api.listTenants(credentials);
      onLogin(credentials);
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        setError("Invalid admin credentials.");
      } else {
        setError(`Could not reach the gateway at ${gatewayLabel}.`);
      }
    } finally {
      setChecking(false);
    }
  };

  return (
    <div className="login-screen">
      <form className="login-form" onSubmit={onSubmit}>
        <Brand />
        <h1 style={{ fontSize: 20 }}>Admin console</h1>
        <p className="hint" style={{ marginTop: -6 }}>
          Tenants, API keys, model versions, and per-tenant usage.
        </p>
        <label>
          Username
          <input value={username} onChange={(e) => setUsername(e.target.value)} />
        </label>
        <label>
          Password
          <input
            type="password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            autoFocus
          />
        </label>
        {error && <p className="error">{error}</p>}
        <button type="submit" className="btn-primary" disabled={checking}>
          {checking ? "Checking…" : "Sign in"}
        </button>
        <p className="login-note">
          HTTP Basic against <code>{gatewayLabel}</code>/api/admin. Credentials stay in
          memory for this tab only — nothing is written to storage.
        </p>
      </form>
    </div>
  );
}

function HealthChip() {
  const [state, setState] = useState<Reachability>("unknown");
  useEffect(() => onReachabilityChange(setState), []);

  const text =
    state === "up" ? "gateway up" : state === "unreachable" ? "unreachable" : "checking";
  const cls =
    state === "up" ? "health health--ok" : state === "unreachable" ? "health health--down" : "health";

  return (
    <span className={cls} title={`Admin API at ${gatewayLabel}`}>
      <span className="dot" />
      {text} · {gatewayLabel}
    </span>
  );
}

export default function App() {
  const [credentials, setCredentials] = useState<Credentials | null>(null);
  const [tab, setTab] = useState<Tab>("tenants");

  if (!credentials) {
    return <LoginForm onLogin={setCredentials} />;
  }

  return (
    <>
      <header className="topbar">
        <Brand />
        <nav>
          {TABS.map((t) => (
            <button
              key={t.id}
              className={tab === t.id ? "active" : ""}
              onClick={() => setTab(t.id)}
            >
              {t.label}
            </button>
          ))}
        </nav>
        <div className="right">
          <HealthChip />
          <button className="btn-quiet btn-sm" onClick={() => setCredentials(null)}>
            Sign out
          </button>
        </div>
      </header>
      <main>
        {tab === "tenants" && <TenantsPage credentials={credentials} />}
        {tab === "models" && <ModelVersionsPage credentials={credentials} />}
        {tab === "usage" && <UsagePage credentials={credentials} />}
      </main>
    </>
  );
}
