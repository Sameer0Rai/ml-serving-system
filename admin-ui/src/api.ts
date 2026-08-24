// Plain fetch, no HTTP client library -- four read-mostly admin pages
// don't need one. Basic auth credentials are held in memory only
// (App.tsx state), never persisted, and attached to every call here.

const BASE_URL = import.meta.env.VITE_GATEWAY_URL ?? "http://localhost:8090";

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

async function request<T>(
  credentials: Credentials,
  path: string,
  options: RequestInit = {},
): Promise<T> {
  const res = await fetch(`${BASE_URL}${path}`, {
    ...options,
    headers: {
      ...(options.body ? { "Content-Type": "application/json" } : {}),
      Authorization: `Basic ${btoa(`${credentials.username}:${credentials.password}`)}`,
      ...options.headers,
    },
  });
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
