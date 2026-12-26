package com.example.lgtmapp.service;

import com.example.lgtmapp.dto.IpfsLink;
import com.example.lgtmapp.properties.IpfsProperties;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class IpfsService {
    private static final Pattern CID = Pattern.compile("[a-zA-Z0-9]+");
    private static final int MAX_FILE_BYTES = 10 * 1024 * 1024;

    private final RestClient kubo;
    private final String gatewayUrl;
    private final JsonMapper jsonMapper;

    public IpfsService(final IpfsProperties properties, final JsonMapper jsonMapper) {
        final var timeout = properties.getApiTimeout();
        final var requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .build());
        requestFactory.setReadTimeout(timeout);

        this.kubo = RestClient.builder()
                .requestFactory(requestFactory)
                .baseUrl(withoutTrailingSlash(properties.getApiUrl()))
                .build();
        this.gatewayUrl = withoutTrailingSlash(properties.getGatewayUrl());
        this.jsonMapper = jsonMapper;
    }

    /** Pins a directory holding the source and its output, and returns where to find it. */
    public IpfsLink publish(final String code, final String output) {
        if (code.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_BYTES
                || output.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("Shared files must not exceed 10 MiB.");
        }
        final var files = new LinkedMultiValueMap<String, Object>();
        files.add("file", file("main.cpp", code));
        files.add("file", file("output.txt", output));

        final var response = kubo.post()
                .uri("/api/v0/add?wrap-with-directory=true&pin=true")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(files)
                .retrieve()
                .body(String.class);

        // Kubo answers with one JSON object per line; the nameless one is the wrapping directory.
        final var cid = Objects.requireNonNullElse(response, "").lines()
                .map(jsonMapper::readTree)
                .filter(entry -> entry.path("Name").asString("missing").isEmpty())
                .map(entry -> entry.path("Hash").asString(""))
                .filter(hash -> CID.matcher(hash).matches())
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Kubo did not return a directory CID."));

        return new IpfsLink(cid, gatewayUrl + "/ipfs/" + cid);
    }

    public Set<String> pinnedSnippets() {
        final var response = kubo.post().uri("/api/v0/pin/ls?type=recursive")
                .retrieve().body(tools.jackson.databind.JsonNode.class);
        if (response == null || !response.isObject()) {
            throw new IllegalStateException("Kubo returned an invalid pin list.");
        }
        if (response.path("Keys").isNull() || response.path("Keys").isMissingNode()) return Set.of();
        if (!response.path("Keys").isObject()) throw new IllegalStateException("Kubo returned an invalid pin list.");
        final var result = new LinkedHashSet<String>();
        for (final var entry : response.path("Keys").properties()) {
            final var cid = entry.getKey();
            if (!validCid(cid)) {
                throw new IllegalStateException("Kubo returned an invalid CID.");
            }
            final var listing = kubo.post().uri(builder -> builder.path("/api/v0/ls")
                            .queryParam("arg", cid).build())
                    .retrieve().body(tools.jackson.databind.JsonNode.class);
            if (listing == null || !listing.path("Objects").isArray() || listing.path("Objects").isEmpty()) {
                throw new IllegalStateException("Kubo returned an invalid directory listing.");
            }
            var codeFound = false;
            var outputFound = false;
            for (final var file : listing.path("Objects").get(0).path("Links")) {
                if (file.path("Type").asInt(-1) == 2) {
                    if ("main.cpp".equals(file.path("Name").asString())) codeFound = true;
                    if ("output.txt".equals(file.path("Name").asString())) outputFound = true;
                }
            }
            if (codeFound && outputFound) result.add(cid);
        }
        return result;
    }

    public void unpin(final String cid) {
        updatePin("rm", cid);
    }

    public void pin(final String cid) {
        updatePin("add", cid);
    }

    private void updatePin(final String operation, final String cid) {
        if (!validCid(cid)) {
            throw new IllegalArgumentException("Invalid IPFS CID.");
        }
        final var response = kubo.post().uri(builder -> builder.path("/api/v0/pin/" + operation)
                        .queryParam("arg", cid).build())
                .retrieve().body(tools.jackson.databind.JsonNode.class);
        if (response != null && response.path("Pins").isArray()) {
            for (final var pin : response.path("Pins")) {
                if (cid.equals(pin.asString())) return;
            }
        }
        throw new IllegalStateException("Kubo returned an invalid pin response.");
    }

    public String readFile(final String cid, final String filename) {
        if (!validCid(cid) || !("main.cpp".equals(filename) || "output.txt".equals(filename))) {
            throw new IllegalArgumentException("Invalid IPFS file.");
        }
        return kubo.post().uri(builder -> builder.path("/api/v0/cat")
                        .queryParam("arg", cid + "/" + filename).build())
                .exchange((request, response) -> {
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new org.springframework.web.client.RestClientException(
                                "Kubo returned HTTP " + response.getStatusCode().value() + " for a shared file.");
                    }
                    final var bytes = response.getBody().readNBytes(MAX_FILE_BYTES + 1);
                    if (bytes.length > MAX_FILE_BYTES) {
                        throw new IllegalStateException("Shared file exceeds the 10 MiB limit.");
                    }
                    return new String(bytes, StandardCharsets.UTF_8);
                });
    }

    public String gatewayUrl(final String cid) {
        if (!validCid(cid)) throw new IllegalArgumentException("Invalid CID.");
        return gatewayUrl + "/ipfs/" + cid;
    }

    private static boolean validCid(final String cid) {
        return cid != null && cid.length() <= 128 && CID.matcher(cid).matches();
    }

    private static ByteArrayResource file(final String name, final String content) {
        return new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return name;
            }
        };
    }

    private static String withoutTrailingSlash(final String url) {
        return url.replaceAll("/+$", "");
    }
}
