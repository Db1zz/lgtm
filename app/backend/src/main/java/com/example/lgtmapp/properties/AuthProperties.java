package com.example.lgtmapp.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "auth")
public class AuthProperties {
    private String frontendUrl = "http://localhost:3000";
    private String keycloakPublicUrl = "http://localhost:8082";
    private String keycloakInternalUrl = "http://keycloak:8080";
    private String realm = "lgtm";
    private String clientId = "lgtm-web";
    private String clientSecret;
    private String adminClientId = "lgtm-cleaner";
    private String adminClientSecret;
    private Duration apiTimeout = Duration.ofSeconds(10);
    private Duration expiryCheckInterval = Duration.ofHours(1);
    private boolean cookieSecure = true;
    private boolean googleEnabled = true;
    private String googleClientId;
    private String googleClientSecret;
}
