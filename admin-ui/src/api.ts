// Plain fetch, no HTTP client library -- four read-mostly admin pages
// don't need one. Basic auth credentials are held in memory only
// (App.tsx state), never persisted, and attached to every call here.

const BASE_URL = import.meta.env.VITE_GATEWAY_URL ?? "http://localhost:8090";

/** Host:port of the gateway this console is pointed at, for the header chip. */
export const gatewayLabel = BASE_URL.replace(/^https?:\/\//, "").replace(/\/$/, "");

export interface Credentials {
  username: string;
  password: string;
}

export interface Tenant {
  id: number;
  name: string;
  tier: string;
  createdAt: string;
}

export interface ApiKey {
  id: number;
  tenantId: number;
  keyPrefix: string;
  revokedAt: string | null;
  createdAt: string;
}

export interface CreatedApiKey {
  id: number;
  key: string;
  keyPrefix: string;
}

export interface ModelVersion {
  id: number;
  alias: string;
  family: string;
  workerPool: string;
  status: string;
  isDefault: boolean;
  weight: number;
  createdAt: string;
}

export interface UsageSummary {
  tenantId: number;
  tenantName: string;
  totalRequests: number;
  avgLatencyMs: number;
  cacheHitRate: number;
  errorRate: number;
  degradedRate: number;
}

export class ApiError extends Error {
  status: number;

  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

// Reachability, derived from the calls the pages already make rather than
// from a polling healthcheck: /status isn't CORS-enabled for this origin
// (only /api/admin/** is), and a second timer hitting the gateway to learn
// something every real call already tells us would be noise.
export type Reachability = "unknown" | "up" | "unreachable";

let reachability: Reachability = "unknown";
const reachabilityListeners = new Set<(state: Reachability) => void>();

export function onReachabilityChange(listener: (state: Reachability) => void): () => void {
  reachabilityListeners.add(listener);
  listener(reachability);
  return () => reachabilityListeners.delete(listener);
}

function setReachability(next: Reachability) {
  if (next === reachability) return;
  reachability = next;
  for (const listener of reachabilityListeners) listener(next);
}

async function request<T>(
  credentials: Credentials,
  path: string,
  options: RequestInit = {},
): Promise<T> {
  let res: Response;
  try {
    res = await fetch(`${BASE_URL}${path}`, {
      ...options,
      headers: {
        ...(options.body ? { "Content-Type": "application/json" } : {}),
        Authorization: `Basic ${btoa(`${credentials.username}:${credentials.password}`)}`,
        ...options.headers,
      },
    });
  } catch (err) {
    // fetch only rejects when the request never got an answer -- that,
    // and not a 4xx/5xx, is what "unreachable" means.
    setReachability("unreachable");
    throw err;
  }
  // Any HTTP response, 401 included, proves the gateway answered.
  setReachability("up");
  if (!res.ok) {
    throw new ApiError(res.status, `${options.method ?? "GET"} ${path} -> ${res.status}`);
  }
  if (res.status === 204) {
    return undefined as T;
  }
  return (await res.json()) as T;
}

export const api = {
  listTenants: (c: Credentials) => request<Tenant[]>(c, "/api/admin/tenants"),
  createTenant: (c: Credentials, name: string, tier: string) =>
    request<Tenant>(c, "/api/admin/tenants", {
      method: "POST",
      body: JSON.stringify({ name, tier }),
    }),
  listKeys: (c: Credentials, tenantId: number) =>
    request<ApiKey[]>(c, `/api/admin/tenants/${tenantId}/keys`),
  createKey: (c: Credentials, tenantId: number) =>
    request<CreatedApiKey>(c, `/api/admin/tenants/${tenantId}/keys`, { method: "POST" }),
  revokeKey: (c: Credentials, keyId: number) =>
    request<ApiKey>(c, `/api/admin/keys/${keyId}/revoke`, { method: "POST" }),
  listModelVersions: (c: Credentials) =>
    request<ModelVersion[]>(c, "/api/admin/model-versions"),
  createModelVersion: (
    c: Credentials,
    body: { alias: string; family: string; workerPool: string; isDefault: boolean; weight: number },
  ) =>
    request<ModelVersion>(c, "/api/admin/model-versions", {
      method: "POST",
      body: JSON.stringify(body),
    }),
  updateModelVersion: (
    c: Credentials,
    id: number,
    body: { status?: string; isDefault?: boolean },
  ) =>
    request<ModelVersion>(c, `/api/admin/model-versions/${id}`, {
      method: "PATCH",
      body: JSON.stringify(body),
    }),
  usage: (c: Credentials) => request<UsageSummary[]>(c, "/api/admin/usage"),
};
