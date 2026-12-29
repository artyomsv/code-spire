/**
 * Build a concise error message from a failed response. An app error body (plain
 * text / JSON — e.g. "Repository must be owner/repo") is surfaced as-is; an HTML body
 * (a Quarkus dev-error page, a 502 from a down service, a proxy page) is NOT a
 * user-facing message, so it collapses to the fallback + status instead of dumping a
 * wall of markup into the UI.
 */
export async function errorMessage(res: Response, fallback: string): Promise<string> {
  const withStatus = `${fallback} (${res.status})`;
  try {
    const contentType = res.headers.get('content-type') ?? '';
    const text = (await res.text()).trim();
    if (!text) return withStatus;
    if (contentType.includes('text/html') || text.startsWith('<')) return withStatus;
    return text.length > 300 ? `${text.slice(0, 300)}…` : text;
  } catch {
    return withStatus;
  }
}

/** Read the response body and throw a concise error (HTML pages collapse to status). */
export async function throwResponse(res: Response, fallback: string): Promise<never> {
  throw new Error(await errorMessage(res, fallback));
}
