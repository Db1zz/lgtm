package com.example.lgtmapp.dto;

/** The IPFS link is null when upload is disabled or fails; ipfsError is set only on failure. */
public record CodeExecuteResponse(
        String output,
        String cid,
        String gatewayUrl,
        String ipfsError
) {}
