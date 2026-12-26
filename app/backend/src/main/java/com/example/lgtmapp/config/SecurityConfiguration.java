package com.example.lgtmapp.config;

import com.example.lgtmapp.properties.AuthProperties;
import com.example.lgtmapp.service.AccountService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Clock;
import java.util.Map;

@Slf4j
@Configuration
public class SecurityConfiguration {
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    CookieSerializer cookieSerializer(final AuthProperties properties) {
        final var serializer = new DefaultCookieSerializer();
        serializer.setUseHttpOnlyCookie(true);
        serializer.setUseSecureCookie(properties.isCookieSecure());
        serializer.setSameSite("Lax");
        return serializer;
    }

    @Bean
    ClientRegistrationRepository clientRegistrations(final AuthProperties properties) {
        final var issuer = properties.getKeycloakPublicUrl() + "/realms/" + properties.getRealm();
        final var internal = properties.getKeycloakInternalUrl() + "/realms/" + properties.getRealm();
        final var registration = ClientRegistration.withRegistrationId("keycloak")
                .clientId(properties.getClientId())
                .clientSecret(properties.getClientSecret())
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(properties.getFrontendUrl() + "/api/auth/callback/keycloak")
                .scope("openid", "profile", "email")
                .authorizationUri(issuer + "/protocol/openid-connect/auth")
                .tokenUri(internal + "/protocol/openid-connect/token")
                .userInfoUri(internal + "/protocol/openid-connect/userinfo")
                .userNameAttributeName("sub")
                .jwkSetUri(internal + "/protocol/openid-connect/certs")
                .issuerUri(issuer)
                .providerConfigurationMetadata(Map.of(
                        "end_session_endpoint", issuer + "/protocol/openid-connect/logout"))
                .clientName("Google")
                .build();
        final var admin = ClientRegistration.withRegistrationId("keycloak-admin")
                .clientId(properties.getAdminClientId())
                .clientSecret(properties.getAdminClientSecret())
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri(internal + "/protocol/openid-connect/token")
                .build();
        return new InMemoryClientRegistrationRepository(registration, admin);
    }

    @Bean
    OAuth2AuthorizedClientManager authorizedClientManager(final ClientRegistrationRepository clients,
                                                           final OAuth2AuthorizedClientService authorizedClients,
                                                           final AuthProperties properties) {
        final var requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(properties.getApiTimeout()).build());
        requestFactory.setReadTimeout(properties.getApiTimeout());
        final var tokenClient = new RestClientClientCredentialsTokenResponseClient();
        final var oauthErrors = new OAuth2ErrorResponseErrorHandler();
        tokenClient.setRestClient(RestClient.builder()
                .requestFactory(requestFactory)
                .configureMessageConverters(converters ->
                        converters.addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(status -> status.isError(),
                        (request, response) -> oauthErrors.handleError(request.getURI(), request.getMethod(), response))
                .build());
        final var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(clients, authorizedClients);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(credentials -> credentials.accessTokenResponseClient(tokenClient)).build());
        return manager;
    }

    @Bean
    SecurityFilterChain security(final HttpSecurity http, final AccountService accounts,
                                final AuthProperties properties, final ClientRegistrationRepository clients)
            throws Exception {
        final var logout = new OidcClientInitiatedLogoutSuccessHandler(clients);
        logout.setPostLogoutRedirectUri(properties.getFrontendUrl() + "/");
        logout.setDefaultTargetUrl(properties.getFrontendUrl() + "/");
        http
                .csrf(csrf -> csrf.csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll());
        if (properties.isGoogleEnabled()) {
            http.oauth2Login(oauth -> oauth
                        .authorizationEndpoint(endpoint -> endpoint.baseUri("/api/auth/login"))
                        .redirectionEndpoint(endpoint -> endpoint.baseUri("/api/auth/callback/*"))
                        .successHandler((request, response, authentication) -> {
                            try {
                                final var principal = (OidcUser) authentication.getPrincipal();
                                final var session = request.getSession();
                                final var previous = accounts.current(session);
                                final var account = accounts.signIn(principal.getSubject(), principal.getGivenName(),
                                        previous != null && previous.guest() ? previous.id() : null);
                                session.setAttribute(AccountService.SESSION_ACCOUNT, account.id());
                                response.sendRedirect(properties.getFrontendUrl() + "/");
                            } catch (final RuntimeException e) {
                                log.warn("Google sign-in could not be completed", e);
                                request.getSession().invalidate();
                                response.sendRedirect(properties.getFrontendUrl() + "/?loginError=1");
                            }
                        }));
        }
        http.logout(configurer -> configurer.logoutUrl("/api/auth/logout").logoutSuccessHandler(logout));
        return http.build();
    }
}
