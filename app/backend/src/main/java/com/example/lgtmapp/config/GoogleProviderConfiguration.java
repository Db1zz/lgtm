package com.example.lgtmapp.config;

import com.example.lgtmapp.properties.AuthProperties;
import com.example.lgtmapp.service.KeycloakAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class GoogleProviderConfiguration implements ApplicationRunner {
    private final AuthProperties properties;
    private final KeycloakAdminService keycloak;

    @Override
    public void run(final ApplicationArguments args) {
        final var id = properties.getGoogleClientId();
        final var secret = properties.getGoogleClientSecret();
        final var hasId = id != null && !id.isBlank();
        final var hasSecret = secret != null && !secret.isBlank();
        if (hasId != hasSecret) throw new IllegalStateException("Both Google OAuth credentials are required.");
        if (properties.isGoogleEnabled() && hasId) keycloak.configureGoogle(id, secret);
    }
}
