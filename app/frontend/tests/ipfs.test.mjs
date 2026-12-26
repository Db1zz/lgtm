import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { test } from "node:test";

const frontend = process.env.TEST_FRONTEND_URL ?? "http://localhost:3000";
const kubo = process.env.TEST_KUBO_API_URL ?? "http://127.0.0.1:5001";
const gateway = process.env.TEST_IPFS_GATEWAY_URL ?? "http://127.0.0.1:8081";

for (const output of ["test output\n", ""]) {
  test(`publishes and pins source with ${output ? "nonempty" : "empty"} output`, async (t) => {
    const code = `// public IPFS integration test ${randomUUID()}\n`;
    const response = await fetch(`${frontend}/api/share`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ code, output }),
    });
    assert.equal(response.status, 200);
    const result = await response.json();
    assert.match(result.cid, /^[a-zA-Z0-9]+$/);
    t.after(async () => {
      const cleanup = await fetch(`${kubo}/api/v0/pin/rm?arg=${result.cid}`, {
        method: "POST",
      });
      assert.ok(cleanup.ok, "Could not remove the test pin");
    });
    assert.ok(result.gatewayUrl.endsWith(`/ipfs/${result.cid}`));
    for (const [file, contents] of [["main.cpp", code], ["output.txt", output]]) {
      const fileResponse = await fetch(`${gateway}/ipfs/${result.cid}/${file}`);
      assert.equal(fileResponse.status, 200);
      assert.equal(await fileResponse.text(), contents);
    }
    const pin = await fetch(`${kubo}/api/v0/pin/ls?arg=${result.cid}`, {
      method: "POST",
    });
    assert.equal(pin.status, 200);
    assert.equal((await pin.json()).Keys[result.cid].Type, "recursive");
  });
}

test("rejects invalid input", async () => {
  for (const body of ["not json", JSON.stringify({ code: 123, output: "" })]) {
    const response = await fetch(`${frontend}/api/share`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body,
    });
    assert.equal(response.status, 400);
  }
});
