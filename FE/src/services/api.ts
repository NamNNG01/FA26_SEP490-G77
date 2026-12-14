import { apiClient } from "./axios";

/**
 * High-level API client that wraps the authenticated Axios instance.
 *
 * The Axios instance attaches the `Authorization: Bearer <accessToken>`
 * header only on protected (authenticated) requests. Public endpoints
 * (login, register, refresh) never carry a Bearer token.
 */
export const api = {
  /**
   * GET <baseURL>/<endpoint>
   */
  async get<T>(endpoint: string): Promise<T> {
    const res = await apiClient.get(endpoint);
    return assertApiResponse<T>(res.data);
  },

  /**
   * POST <baseURL>/<endpoint>
   */
  async post<T>(endpoint: string, body?: unknown): Promise<T> {
    const res = await apiClient.post(endpoint, body);
    return assertApiResponse<T>(res.data);
  },

  /**
   * PUT <baseURL>/<endpoint>
   */
  async put<T>(endpoint: string, body?: unknown): Promise<T> {
    const res = await apiClient.put(endpoint, body);
    return assertApiResponse<T>(res.data);
  },

  /**
   * PATCH <baseURL>/<endpoint>
   */
  async patch<T>(endpoint: string, body?: unknown): Promise<T> {
    const res = await apiClient.patch(endpoint, body);
    return assertApiResponse<T>(res.data);
  },

  /**
   * DELETE <baseURL>/<endpoint>
   */
  async delete<T>(endpoint: string): Promise<T> {
    const res = await apiClient.delete(endpoint);
    return assertApiResponse<T>(res.data);
  },

  /**
   * Raw request (use for non-standard options, e.g. a longer timeout).
   */
  async request<T>(options: {
    method: "get" | "post" | "put" | "patch" | "delete";
    url: string;
    data?: unknown;
    /** Overrides the client's default timeout (ms). */
    timeout?: number;
  }): Promise<T> {
    const res = await apiClient.request(options);
    return assertApiResponse<T>(res.data);
  },
};

export function assertApiResponse<T>(body: T): T {
  if (body && typeof body === "object" && "success" in body) {
    const response = body as { success?: unknown; message?: unknown };
    if (response.success === false) {
      throw new Error(
        typeof response.message === "string" && response.message.trim()
          ? response.message
          : "The request failed.",
      );
    }
  }
  return body;
}
