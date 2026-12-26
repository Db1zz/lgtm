package com.example.lgtmapp.service;

import com.example.lgtmapp.properties.AuthProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.HttpClientErrorException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.http.HttpClient;

@Service
public class KeycloakAdminService {
    private final AuthProperties properties;
    private final OAuth2AuthorizedClientManager authorizedClients;
    private final RestClient client;

    public KeycloakAdminService(final AuthProperties properties, final OAuth2AuthorizedClientManager authorizedClients) {
        this.properties = properties;
        this.authorizedClients = authorizedClients;
        final var timeout = properties.getApiTimeout();
        final var requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(timeout).build());
        requestFactory.setReadTimeout(timeout);
        client = RestClient.builder()
                .baseUrl(properties.getKeycloakInternalUrl())
                .requestFactory(requestFactory)
                .build();
    }

    public void requireGoogleIdentity(final String subject) {
        final var identities = client.get()
                .uri("/admin/realms/{realm}/users/{id}/federated-identity", properties.getRealm(), subject)
                .headers(headers -> headers.setBearerAuth(accessToken()))
                .retrieve().body(JsonNode.class);
        if (identities == null || !identities.isArray()) {
            throw new IllegalStateException("Keycloak returned an invalid identity list.");
        }
        for (final var identity : identities) {
            if ("google".equals(identity.path("identityProvider").asString())) {
                return;
            }
        }
        throw new IllegalStateException("Only Google identities are currently supported.");
    }

    public void configureGoogle(final String clientId, final String clientSecret) {
        final var token = accessToken();
        final var provider = client.get()
                .uri("/admin/realms/{realm}/identity-provider/instances/google", properties.getRealm())
                .headers(headers -> headers.setBearerAuth(token))
                .retrieve().body(JsonNode.class);
        if (!(provider instanceof final ObjectNode object)
                || !(object.path("config") instanceof final ObjectNode config)) {
            throw new IllegalStateException("Keycloak returned an invalid Google identity provider.");
        }
        config.put("clientId", clientId);
        config.put("clientSecret", clientSecret);
        client.put()
                .uri("/admin/realms/{realm}/identity-provider/instances/google", properties.getRealm())
                .headers(headers -> headers.setBearerAuth(token))
                .contentType(MediaType.APPLICATION_JSON)
                .body(object)
                .retrieve().toBodilessEntity();
    }

    public void deleteUser(final String subject) {
        final var token = accessToken();
        try {
            client.delete()
                    .uri("/admin/realms/{realm}/users/{id}", properties.getRealm(), subject)
                    .headers(headers -> headers.setBearerAuth(token))
                    .retrieve().toBodilessEntity();
        } catch (final HttpClientErrorException.NotFound e) {
            // Deleting an already-removed identity is idempotent.
        }
    }

    private String accessToken() {
        final var request = OAuth2AuthorizeRequest.withClientRegistrationId("keycloak-admin")
                .principal("keycloak-admin").build();
        final var authorized = authorizedClients.authorize(request);
        if (authorized == null) throw new IllegalStateException("Keycloak admin authorization failed.");
        return authorized.getAccessToken().getTokenValue();
    }
}
