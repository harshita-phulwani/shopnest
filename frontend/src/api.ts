/** A small client for the backend. The session is an HttpOnly cookie, so no token is ever stored here. */

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
  ) {
    super(code);
  }
}

export class Client {
  private csrf = "";

  setCsrf(token: string) {
    this.csrf = token;
  }

  get<T>(path: string): Promise<T> {
    return this.send<T>("GET", path);
  }

  post<T>(path: string, body: unknown = {}): Promise<T> {
    return this.send<T>("POST", path, body);
  }

  private async send<T>(method: string, path: string, body?: unknown): Promise<T> {
    let response: Response;
    try {
      response = await fetch(path, {
        method,
        credentials: "same-origin",
        headers: method === "GET" ? {} : { "Content-Type": "application/json", "X-CSRF-Token": this.csrf },
        body: body === undefined ? undefined : JSON.stringify(body),
      });
    } catch {
      throw new ApiError(0, "OFFLINE");
    }
    const text = await response.text();
    let data: unknown = null;
    try {
      data = text ? JSON.parse(text) : null;
    } catch {
      throw new ApiError(response.status, "TRY_AGAIN");
    }
    if (!response.ok) {
      const code = (data as { error?: string } | null)?.error;
      throw new ApiError(response.status, code ?? "TRY_AGAIN");
    }
    return data as T;
  }
}

/** Customers and staff have separate sessions, so they have separate clients. */
export const customerApi = new Client();
export const staffApi = new Client();
