import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { cp, readdir } from "node:fs/promises";
import { createServer } from "node:http";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const standalone = fileURLToPath(new URL("../.next/standalone/server.js", import.meta.url));

await cp(new URL("../public/", import.meta.url), new URL("../.next/standalone/public/", import.meta.url), { recursive: true });
await cp(new URL("../.next/static/", import.meta.url), new URL("../.next/standalone/.next/static/", import.meta.url), { recursive: true });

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

test("one production build honors runtime backend and editor settings", async (t) => {
  const backend = await listen(async (request, response) => {
    let body = "";
    for await (const chunk of request) body += chunk;
    response.writeHead(201, { "Content-Type": "application/json" });
    response.end(JSON.stringify({ url: request.url, body }));
  });

  test("the editor and Google sign-in assets are served locally by the production build", async (t) => {
    const frontend = await startFrontend(t, { MONACO_VS_URL: undefined });
    const config = await (await fetch(`${frontend}/api/editor-config`)).json();
    assert.equal(config.monacoVsUrl, "/monaco/vs");
    const workers = await readdir(new URL("../node_modules/monaco-editor/min/vs/assets/", import.meta.url));
    const worker = workers.find((name) => /^editor\.worker-.*\.js$/.test(name));
    assert.ok(worker, "Monaco editor worker is present");
    for (const asset of ["loader.js", "editor/editor.main.js", "editor/editor.main.css", "nls/lang/fr.js", `assets/${worker}`]) {
      const response = await fetch(`${frontend}${config.monacoVsUrl}/${asset}`);
      assert.equal(response.status, 200, asset);
      assert.ok((await response.text()).length > 0, asset);
    }
    const button = await fetch(`${frontend}/google-signin.png`);
    assert.equal(button.status, 200);
    assert.match(button.headers.get("content-type"), /^image\/png/);
    assert.ok((await button.arrayBuffer()).byteLength > 0);
  });
  const otherBackend = await listen((_request, response) => response.end("other backend"));
  t.after(() => {
    for (const server of [backend, otherBackend]) {
      server.closeAllConnections();
      server.close();
    }
  });

  const frontend = await startFrontend(t, {
    BACKEND_URL: `${origin(backend)}/`,
    MONACO_VS_URL: "http://monaco.test/vs",
  });
  const config = await fetch(`${frontend}/api/editor-config`);
  assert.equal((await config.json()).monacoVsUrl, "http://monaco.test/vs");
  const response = await fetch(`${frontend}/api/code/execute?uploadToIpfs=false`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: '{"example":true}',
  });
  assert.equal(response.status, 201);
  assert.deepEqual(await response.json(), {
    url: "/api/code/execute?uploadToIpfs=false",
    body: '{"example":true}',
  });

  const otherFrontend = await startFrontend(t, {
    BACKEND_URL: origin(otherBackend),
    MONACO_VS_URL: "/internal/vs",
  });
  assert.equal((await (await fetch(`${otherFrontend}/api/editor-config`)).json()).monacoVsUrl, "/internal/vs");
  assert.equal(await (await fetch(`${otherFrontend}/api/code/execute`)).text(), "other backend");
  otherBackend.closeAllConnections();
  await new Promise((resolve) => otherBackend.close(resolve));
  const unavailable = await fetch(`${otherFrontend}/api/code/execute`);
  assert.equal(unavailable.status, 502);
  assert.equal(await unavailable.text(), "Could not reach the backend.");
});
