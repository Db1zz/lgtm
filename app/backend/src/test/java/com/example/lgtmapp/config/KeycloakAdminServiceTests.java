package com.example.lgtmapp.config;

import com.example.lgtmapp.properties.AuthProperties;
import com.example.lgtmapp.service.KeycloakAdminService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KeycloakAdminServiceTests {
    private final HttpServer server;

    KeycloakAdminServiceTests() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void usesSpringClientCredentialsAndUpdatesProvider() {
        final var tokenRequests = new AtomicInteger();
        final var updatedProvider = new AtomicReference<String>();
        server.createContext("/realms/lgtm/protocol/openid-connect/token", exchange -> {
            tokenRequests.incrementAndGet();
            assertTrue(exchange.getRequestHeaders().getFirst("Authorization").startsWith("Basic "));
            respond(exchange, 200, "{\"access_token\":\"synthetic-token\",\"token_type\":\"Bearer\",\"expires_in\":300}");
        });
        server.createContext("/admin/realms/lgtm/identity-provider/instances/google", exchange -> {
            assertEquals("Bearer synthetic-token", exchange.getRequestHeaders().getFirst("Authorization"));
            if (exchange.getRequestMethod().equals("GET")) {
                respond(exchange, 200, "{\"config\":{\"clientId\":\"old\",\"clientSecret\":\"masked\"}}");
            } else {
                updatedProvider.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                respond(exchange, 204, "");
            }
        });
        final var properties = new AuthProperties();
        properties.setKeycloakInternalUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setClientSecret("synthetic-web-secret");
        properties.setAdminClientSecret("synthetic-admin-secret");
        final var configuration = new SecurityConfiguration();
        final var registrations = configuration.clientRegistrations(properties);
        final var manager = configuration.authorizedClientManager(registrations,
                new InMemoryOAuth2AuthorizedClientService(registrations), properties);
        final var service = new KeycloakAdminService(properties, manager);

        service.configureGoogle("new-client", "synthetic-google-secret");

        final var config = JsonMapper.builder().build().readTree(updatedProvider.get()).path("config");
        assertEquals("new-client", config.path("clientId").asString());
        assertEquals("synthetic-google-secret", config.path("clientSecret").asString());
        assertEquals(1, tokenRequests.get());
    }

    @Test
    void configuresOnlyWhenGoogleCredentialsAreCompleteAndEnabled() {
        final var properties = new AuthProperties();
        final var keycloak = mock(KeycloakAdminService.class);
        final var runner = new GoogleProviderConfiguration(properties, keycloak);
        properties.setGoogleClientId("client");
        assertThrows(IllegalStateException.class, () -> runner.run(null));
        properties.setGoogleClientSecret("synthetic-secret");
        properties.setGoogleEnabled(false);
        runner.run(null);
        verifyNoInteractions(keycloak);
        properties.setGoogleEnabled(true);
        runner.run(null);
        verify(keycloak).configureGoogle("client", "synthetic-secret");
    }

    private static void respond(final com.sun.net.httpserver.HttpExchange exchange, final int status,
                                final String body) throws IOException {
        final var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
