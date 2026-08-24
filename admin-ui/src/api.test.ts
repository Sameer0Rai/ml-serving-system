import { afterEach, describe, expect, it, vi } from "vitest";
import { api, ApiError, type Credentials } from "./api";

const credentials: Credentials = { username: "admin", password: "s3cret" };

function mockFetchOnce(response: { ok: boolean; status: number; json?: () => Promise<unknown> }) {
  const fetchMock = vi.fn().mockResolvedValue(response);
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("request() -- the shared fetch wrapper every api.* call goes through", () => {
  it("targets the gateway base URL with the given path", async () => {
    const fetchMock = mockFetchOnce({ ok: true, status: 200, json: async () => [] });

    await api.listTenants(credentials);

    expect(fetchMock).toHaveBeenCalledWith(
      "http://localhost:8090/api/admin/tenants",
      expect.anything(),
    );
  });

  it("attaches HTTP Basic auth built from the given credentials", async () => {
    const fetchMock = mockFetchOnce({ ok: true, status: 200, json: async () => [] });

    await api.listTenants(credentials);

    const [, init] = fetchMock.mock.calls[0];
    const headers = init.headers as Record<string, string>;
    expect(headers.Authorization).toBe(`Basic ${btoa("admin:s3cret")}`);
  });

  it("only sets Content-Type when the request has a body", async () => {
    const fetchMock = mockFetchOnce({ ok: true, status: 200, json: async () => [] });

    await api.listTenants(credentials); // GET, no body

    const [, init] = fetchMock.mock.calls[0];
    const headers = init.headers as Record<string, string>;
    expect(headers["Content-Type"]).toBeUndefined();
  });

  it("sets Content-Type: application/json when the request has a body", async () => {
    const fetchMock = mockFetchOnce({ ok: true, status: 200, json: async () => ({ id: 1 }) });

    await api.createTenant(credentials, "acme", "pro");

    const [, init] = fetchMock.mock.calls[0];
    const headers = init.headers as Record<string, string>;
    expect(headers["Content-Type"]).toBe("application/json");
  });

  it("throws ApiError with the response status on a non-ok response", async () => {
    mockFetchOnce({ ok: false, status: 404 });

    await expect(api.listTenants(credentials)).rejects.toMatchObject(
      new ApiError(404, "GET /api/admin/tenants -> 404"),
    );
  });

  it("does not attempt to parse a body on 204 No Content", async () => {
    const jsonSpy = vi.fn();
    mockFetchOnce({ ok: true, status: 204, json: jsonSpy });

    const result = await api.revokeKey(credentials, 7);

    expect(result).toBeUndefined();
    expect(jsonSpy).not.toHaveBeenCalled();
  });

  it("returns the parsed JSON body on a successful response", async () => {
    const tenant = { id: 1, name: "acme", tier: "pro", createdAt: "2026-01-01T00:00:00Z" };
    mockFetchOnce({ ok: true, status: 201, json: async () => tenant });

    const result = await api.createTenant(credentials, "acme", "pro");

    expect(result).toEqual(tenant);
  });
});

describe("api.* methods build the correct request shape", () => {
  it("createTenant POSTs the name and tier as JSON", async () => {
    const fetchMock = mockFetchOnce({ ok: true, status: 201, json: async () => ({}) });

    await api.createTenant(credentials, "acme", "pro");

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe("http://localhost:8090/api/admin/tenants");
    expect(init.method).toBe("POST");
    expect(JSON.parse(init.body as string)).toEqual({ name: "acme", tier: "pro" });
  });

  it("listKeys scopes the path to the given tenant", async () => {
    const fetchMock = mockFetchOnce({ ok: true, status: 200, json: async () => [] });

    await api.listKeys(credentials, 42);

    expect(fetchMock).toHaveBeenCalledWith(
      "http://localhost:8090/api/admin/tenants/42/keys",
      expect.anything(),
    );
  });

  it("createKey POSTs with no body", async () => {
    const fetchMock = mockFetchOnce({
      ok: true,
      status: 201,
      json: async () => ({ id: 1, key: "gw_x", keyPrefix: "gw_x" }),
    });

    await api.createKey(credentials, 42);

    const [, init] = fetchMock.mock.calls[0];
    expect(init.method).toBe("POST");
    expect(init.body).toBeUndefined();
  });

  it("updateModelVersion PATCHes only the given fields", async () => {
    const fetchMock = mockFetchOnce({ ok: true, status: 200, json: async () => ({}) });

    await api.updateModelVersion(credentials, 5, { isDefault: true });

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe("http://localhost:8090/api/admin/model-versions/5");
    expect(init.method).toBe("PATCH");
    expect(JSON.parse(init.body as string)).toEqual({ isDefault: true });
  });

  it("usage fetches the aggregate summary endpoint", async () => {
    const fetchMock = mockFetchOnce({ ok: true, status: 200, json: async () => [] });

    await api.usage(credentials);

    expect(fetchMock).toHaveBeenCalledWith(
      "http://localhost:8090/api/admin/usage",
      expect.anything(),
    );
  });
});
