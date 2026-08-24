import { useState } from "react";
import "./App.css";
import { api, ApiError, type Credentials } from "./api";
import { TenantsPage } from "./pages/TenantsPage";
import { ModelVersionsPage } from "./pages/ModelVersionsPage";
import { UsagePage } from "./pages/UsagePage";

type Tab = "tenants" | "models" | "usage";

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
        setError(`Could not reach the gateway: ${String(err)}`);
      }
    } finally {
      setChecking(false);
    }
  };

  return (
    <div className="login-screen">
      <form className="login-form" onSubmit={onSubmit}>
        <h1>ML Gateway Admin</h1>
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
          />
        </label>
        {error && <p className="error">{error}</p>}
        <button type="submit" disabled={checking}>
          {checking ? "Checking..." : "Sign in"}
        </button>
      </form>
    </div>
  );
}

export default function App() {
  const [credentials, setCredentials] = useState<Credentials | null>(null);
  const [tab, setTab] = useState<Tab>("tenants");

  if (!credentials) {
    return <LoginForm onLogin={setCredentials} />;
  }

  return (
    <div className="app">
      <header>
        <h1>ML Gateway Admin</h1>
        <nav>
          <button className={tab === "tenants" ? "active" : ""} onClick={() => setTab("tenants")}>
            Tenants &amp; Keys
          </button>
          <button className={tab === "models" ? "active" : ""} onClick={() => setTab("models")}>
            Model Versions
          </button>
          <button className={tab === "usage" ? "active" : ""} onClick={() => setTab("usage")}>
            Usage
          </button>
        </nav>
        <button className="signout" onClick={() => setCredentials(null)}>
          Sign out
        </button>
      </header>
      <main>
        {tab === "tenants" && <TenantsPage credentials={credentials} />}
        {tab === "models" && <ModelVersionsPage credentials={credentials} />}
        {tab === "usage" && <UsagePage credentials={credentials} />}
      </main>
    </div>
  );
}
