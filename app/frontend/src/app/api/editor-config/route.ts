import { connection } from "next/server";

export async function GET() {
  await connection();
  return Response.json(
    { monacoVsUrl: process.env.MONACO_VS_URL ?? "/monaco/vs" },
    { headers: { "Cache-Control": "no-store" } }
  );
}
