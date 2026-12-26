package com.example.lgtmapp;

import com.example.lgtmapp.properties.IpfsProperties;
import com.example.lgtmapp.service.IpfsService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class IpfsServiceTests {
    private final HttpServer fakeKubo;

    IpfsServiceTests() throws IOException {
        fakeKubo = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fakeKubo.start();
    }

    @AfterEach
    void stopFakeKubo() {
        fakeKubo.stop(0);
    }

    @Test
    void uploadsSourceAndOutputAsOneDirectory() {
        final var request = new AtomicReference<String>();
        respond(200, """
                {"Name":"main.cpp","Hash":"filecid"}
                {"Name":"output.txt","Hash":"othercid"}
                {"Name":"","Hash":"directorycid"}
                """, request);

        final var link = service(Duration.ofSeconds(5)).publish("int main() {}", "the output");

        assertEquals("directorycid", link.cid());
        assertEquals("http://gateway.test/ipfs/directorycid", link.gatewayUrl());
        assertTrue(request.get().startsWith("POST /api/v0/add?wrap-with-directory=true&pin=true"));
        assertTrue(request.get().contains("filename=\"main.cpp\""));
        assertTrue(request.get().contains("int main() {}"));
        assertTrue(request.get().contains("filename=\"output.txt\""));
        assertTrue(request.get().contains("the output"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "{\"Name\":\"main.cpp\",\"Hash\":\"filecid\"}",
            "{\"Name\":\"\",\"Hash\":\"../not-a-cid\"}",
            "not json",
    })
    void rejectsAnswersWithoutADirectoryCid(final String answer) {
        respond(200, answer, new AtomicReference<>());

        assertThrows(RuntimeException.class, () -> service(Duration.ofSeconds(5)).publish("code", "output"));
    }

    @Test
    void failsWhenKuboReportsAnError() {
        respond(500, "broken", new AtomicReference<>());

        assertThrows(RuntimeException.class, () -> service(Duration.ofSeconds(5)).publish("code", "output"));
    }

    @Test
    void acceptsAnEmptyPinList() {
        respond(200, "{\"Keys\":null}", new AtomicReference<>());
        assertTrue(service(Duration.ofSeconds(5)).pinnedSnippets().isEmpty());
    }

    @Test
    void unpinsOnlyAValidatedCid() {
        final var request = new AtomicReference<String>();
        respond(200, "{\"Pins\":[\"testcid\"]}", request);

        service(Duration.ofSeconds(5)).unpin("testcid");

        assertTrue(request.get().startsWith("POST /api/v0/pin/rm?arg=testcid"));
        assertThrows(IllegalArgumentException.class, () -> service(Duration.ofSeconds(5)).unpin("../bad"));
    }

    @Test
    void rejectsInvalidPinResponses() {
        respond(200, "{\"Pins\":[\"differentcid\"]}", new AtomicReference<>());
        assertThrows(IllegalStateException.class, () -> service(Duration.ofSeconds(5)).unpin("testcid"));
    }

    @Test
    void limitsUntrustedSharedFiles() {
        respond(200, "x".repeat(10 * 1024 * 1024 + 1), new AtomicReference<>());
        assertThrows(IllegalStateException.class,
                () -> service(Duration.ofSeconds(10)).readFile("validcid", "main.cpp"));
        assertThrows(IllegalArgumentException.class,
                () -> service(Duration.ofSeconds(10)).publish("x".repeat(10 * 1024 * 1024 + 1), ""));
    }

    @Test
    void reportsSharedFileReadErrors() {
        respond(500, "broken", new AtomicReference<>());
        assertThrows(org.springframework.web.client.RestClientException.class,
                () -> service(Duration.ofSeconds(5)).readFile("validcid", "main.cpp"));
    }

    @Test
    void givesUpAfterTheConfiguredTimeout() {
        fakeKubo.createContext("/", exchange -> {
            try {
                Thread.sleep(5000);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });

        assertTimeoutPreemptively(Duration.ofSeconds(4), () ->
                assertThrows(RuntimeException.class,
                        () -> service(Duration.ofMillis(200)).publish("code", "output")));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "IPFS_TEST_API_URL", matches = ".+")
    void pinsContentOnARealNode() throws Exception {
        final var properties = new IpfsProperties();
        properties.setApiUrl(System.getenv("IPFS_TEST_API_URL"));
        final var code = "// public IPFS integration test " + UUID.randomUUID();
        final var client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();
        final var ipfs = new IpfsService(properties, JsonMapper.builder().build());
        final var link = ipfs.publish(code, "");

        try {
            assertEquals(code, rpc(client, properties.getApiUrl(), "cat?arg=" + link.cid() + "/main.cpp").body());
            assertEquals("", rpc(client, properties.getApiUrl(), "cat?arg=" + link.cid() + "/output.txt").body());
            assertTrue(rpc(client, properties.getApiUrl(), "pin/ls?arg=" + link.cid()).body().contains("recursive"));
        } finally {
            ipfs.unpin(link.cid());
        }
    }

    private static HttpResponse<String> rpc(final HttpClient client, final String apiUrl, final String command)
            throws IOException, InterruptedException {
        final var request = HttpRequest.newBuilder(URI.create(apiUrl + "/api/v0/" + command))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private IpfsService service(final Duration timeout) {
        final var properties = new IpfsProperties();
        properties.setApiUrl("http://127.0.0.1:" + fakeKubo.getAddress().getPort() + "/");
        properties.setApiTimeout(timeout);
        properties.setGatewayUrl("http://gateway.test/");
        return new IpfsService(properties, JsonMapper.builder().build());
    }

    private void respond(final int status, final String body, final AtomicReference<String> request) {
        fakeKubo.createContext("/", exchange -> {
            request.set(exchange.getRequestMethod() + " " + exchange.getRequestURI() + "\n"
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            final var bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }
}
