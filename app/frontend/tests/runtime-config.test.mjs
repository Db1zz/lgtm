import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { createServer } from "node:http";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const standalone = fileURLToPath(new URL("../.next/standalone/server.js", import.meta.url));

async function listen(handler) {
  const server = createServer(handler);
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  return server;
}

function origin(server) {
  return `http://127.0.0.1:${server.address().port}`;
}

async function startFrontend(t, env) {
  const reservation = await listen(() => {});
  const port = reservation.address().port;
  await new Promise((resolve) => reservation.close(resolve));

  const child = spawn(process.execPath, [standalone], {
    env: { ...process.env, ...env, PORT: String(port), HOSTNAME: "127.0.0.1" },
    stdio: ["ignore", "pipe", "pipe"],
  });
  let logs = "";
  child.stdout.on("data", (chunk) => { logs += chunk; });
  child.stderr.on("data", (chunk) => { logs += chunk; });
  t.after(() => {
    if (child.exitCode !== null) return;
    return new Promise((resolve) => {
      child.once("exit", resolve);
      child.kill();
    });
  });

  const url = `http://127.0.0.1:${port}`;
  for (let attempt = 0; attempt < 100; attempt++) {
    if (child.exitCode !== null) throw new Error(`Frontend exited: ${logs}`);
    try {
      await fetch(url);
      return url;
    } catch {
      await new Promise((resolve) => setTimeout(resolve, 200));
    }
  }
  throw new Error(`Frontend did not start: ${logs}`);
}

test("one production build honors runtime backend and IPFS settings", async (t) => {
  const backend = await listen(async (request, response) => {
    let body = "";
    for await (const chunk of request) body += chunk;
    response.writeHead(201, { "Content-Type": "application/json" });
    response.end(JSON.stringify({ url: request.url, body }));
  });
  const otherBackend = await listen((_request, response) => response.end("other backend"));
  const kubo = await listen(async (request, response) => {
    request.resume();
    await new Promise((resolve) => request.on("end", resolve));
    response.end('{"Name":"", "Hash":"testcid123"}\n');
  });
  const slowKubo = await listen(async (_request, response) => {
    await new Promise((resolve) => setTimeout(resolve, 300));
    response.end('{"Name":"", "Hash":"testcid123"}\n');
  });
  t.after(() => {
    for (const server of [backend, otherBackend, kubo, slowKubo]) {
      server.closeAllConnections();
      server.close();
    }
  });

  const frontend = await startFrontend(t, {
    BACKEND_URL: `${origin(backend)}/`,
    KUBO_API_URL: origin(kubo),
    IPFS_GATEWAY_URL: "http://gateway.test/",
    KUBO_API_TIMEOUT_MS: "5000",
    MONACO_VS_URL: "http://monaco.test/vs",
  });
  const config = await fetch(`${frontend}/api/editor-config`);
  assert.equal((await config.json()).monacoVsUrl, "http://monaco.test/vs");
  const response = await fetch(`${frontend}/api/code/execute?test=1`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: '{"example":true}',
  });
  assert.equal(response.status, 201);
  assert.deepEqual(await response.json(), {
    url: "/api/code/execute?test=1",
    body: '{"example":true}',
  });

  const share = await fetch(`${frontend}/api/share`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ code: "synthetic", output: "test" }),
  });
  assert.equal(share.status, 200);
  assert.equal((await share.json()).gatewayUrl, "http://gateway.test/ipfs/testcid123");

  const otherFrontend = await startFrontend(t, {
    BACKEND_URL: origin(otherBackend),
    KUBO_API_URL: origin(slowKubo),
    KUBO_API_TIMEOUT_MS: "50",
    MONACO_VS_URL: "/internal/vs",
  });
  assert.equal((await (await fetch(`${otherFrontend}/api/editor-config`)).json()).monacoVsUrl, "/internal/vs");
  assert.equal(await (await fetch(`${otherFrontend}/api/code/execute`)).text(), "other backend");
  otherBackend.closeAllConnections();
  await new Promise((resolve) => otherBackend.close(resolve));
  const unavailable = await fetch(`${otherFrontend}/api/code/execute`);
  assert.equal(unavailable.status, 502);
  assert.equal(await unavailable.text(), "Could not reach the backend.");
  const timedOut = await fetch(`${otherFrontend}/api/share`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ code: "", output: "" }),
  });
  assert.equal(timedOut.status, 502);

  const invalidFrontend = await startFrontend(t, { KUBO_API_TIMEOUT_MS: "invalid" });
  const invalid = await fetch(`${invalidFrontend}/api/share`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ code: "", output: "" }),
  });
  assert.equal(invalid.status, 500);
});
