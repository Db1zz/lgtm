import { connection } from "next/server";

export async function GET() {
  await connection();
  return Response.json(
    { monacoVsUrl: process.env.MONACO_VS_URL ?? "https://cdn.jsdelivr.net/npm/monaco-editor@0.55.1/min/vs" },
    { headers: { "Cache-Control": "no-store" } }
  );
}
