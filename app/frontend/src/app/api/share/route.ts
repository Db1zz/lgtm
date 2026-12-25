import { NextResponse } from "next/server";

export async function POST(request: Request) {
  const pinataJwt = process.env.PINATA_JWT;
  if (!pinataJwt) {
    return NextResponse.json(
      { error: "IPFS sharing is not configured" },
      { status: 503 }
    );
  }

  const body = await request.json();
  const pinataResponse = await fetch(
    "https://api.pinata.cloud/pinning/pinJSONToIPFS",
    {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${pinataJwt}`,
      },
      body: JSON.stringify({
        pinataContent: {
          langType: "C++",
          code: body.code,
          output: body.output,
        },
        pinataMetadata: {
          name: "LGTM C++ execution",
        },
      }),
    }
  );

  if (!pinataResponse.ok) {
    return NextResponse.json(
      { error: "Could not upload the execution to IPFS" },
      { status: 502 }
    );
  }

  const result = await pinataResponse.json();
  const cid = result.IpfsHash;

  return NextResponse.json({
    cid,
    ipfsUrl: `ipfs://${cid}`,
    gatewayUrl: `https://gateway.pinata.cloud/ipfs/${cid}`,
  });
}
