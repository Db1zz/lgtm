import { NextResponse } from "next/server";

export async function POST(request: Request) {
  let body: unknown;
  try {
    body = await request.json();
  } catch {
    return NextResponse.json({ error: "Invalid JSON request." }, { status: 400 });
  }

  if (
    typeof body !== "object" ||
    body === null ||
    !("code" in body) ||
    !("output" in body) ||
    typeof body.code !== "string" ||
    typeof body.output !== "string"
  ) {
    return NextResponse.json(
      { error: "Code and output must be strings." },
      { status: 400 }
    );
  }

  const files = new FormData();
  files.append("file", new Blob([body.code], { type: "text/plain" }), "main.cpp");
  files.append("file", new Blob([body.output], { type: "text/plain" }), "output.txt");

  const timeout = Number(process.env.KUBO_API_TIMEOUT_MS ?? "30000");
  if (!Number.isSafeInteger(timeout) || timeout < 1 || timeout > 2147483647) {
    console.error("KUBO_API_TIMEOUT_MS must be an integer between 1 and 2147483647.");
    return NextResponse.json({ error: "Invalid IPFS timeout configuration." }, { status: 500 });
  }

  try {
    const apiUrl = process.env.KUBO_API_URL ?? "http://127.0.0.1:5001";
    const response = await fetch(
      `${apiUrl.replace(/\/+$/, "")}/api/v0/add?wrap-with-directory=true&pin=true`,
      { method: "POST", body: files, signal: AbortSignal.timeout(timeout) }
    );
    if (!response.ok) {
      console.error("Kubo upload failed:", response.status, await response.text());
      return NextResponse.json(
        { error: "Could not upload the execution to IPFS." },
        { status: 502 }
      );
    }

    const entries: unknown[] = (await response.text())
      .trim()
      .split("\n")
      .map((line) => JSON.parse(line));
    const directory = entries.find(
      (entry): entry is { Name: string; Hash: string } =>
        typeof entry === "object" &&
        entry !== null &&
        "Name" in entry &&
        entry.Name === "" &&
        "Hash" in entry &&
        typeof entry.Hash === "string" &&
        /^[a-zA-Z0-9]+$/.test(entry.Hash)
    );
    if (!directory) {
      throw new Error("Kubo did not return a directory CID.");
    }

    const gateway = (process.env.IPFS_GATEWAY_URL ?? "http://localhost:8081")
      .replace(/\/+$/, "");
    return NextResponse.json({
      cid: directory.Hash,
      ipfsUrl: `ipfs://${directory.Hash}`,
      gatewayUrl: `${gateway}/ipfs/${directory.Hash}`,
    });
  } catch (error) {
    console.error("IPFS upload failed:", error);
    return NextResponse.json(
      { error: "Could not upload the execution to IPFS. Check that Kubo is running." },
      { status: 502 }
    );
  }
}
