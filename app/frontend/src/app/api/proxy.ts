export async function proxy(request: Request) {
  const incoming = new URL(request.url);
  const backend = (process.env.BACKEND_URL ?? "http://localhost:8080").replace(/\/+$/, "");
  const headers = new Headers(request.headers);
  for (const name of ["host", "connection", "content-length", "transfer-encoding"]) {
    headers.delete(name);
  }

  try {
    const response = await fetch(`${backend}${incoming.pathname}${incoming.search}`, {
      method: request.method,
      headers,
      body: request.method === "GET" || request.method === "HEAD"
        ? undefined
        : await request.arrayBuffer(),
      redirect: "manual",
    });
    const responseHeaders = new Headers(response.headers);
    for (const name of ["connection", "content-encoding", "content-length", "transfer-encoding", "set-cookie"]) {
      responseHeaders.delete(name);
    }
    for (const cookie of response.headers.getSetCookie()) {
      responseHeaders.append("set-cookie", cookie);
    }
    return new Response(response.body, {
      status: response.status,
      statusText: response.statusText,
      headers: responseHeaders,
    });
  } catch (error) {
    console.error("Backend request failed:", error);
    return new Response("Could not reach the backend.", { status: 502 });
  }
}
