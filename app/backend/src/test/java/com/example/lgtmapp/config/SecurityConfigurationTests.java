package com.example.lgtmapp.config;

import com.example.lgtmapp.properties.AuthProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.session.web.http.CookieSerializer.CookieValue;

import static org.junit.jupiter.api.Assertions.*;

class SecurityConfigurationTests {
    @Test
    void sessionCookieIsSecureByDefaultAndSupportsExplicitLocalOverride() {
        final var properties = new AuthProperties();
        final var configuration = new SecurityConfiguration();
        final var secureResponse = new MockHttpServletResponse();
        configuration.cookieSerializer(properties).writeCookieValue(
                new CookieValue(new MockHttpServletRequest(), secureResponse, "session"));
        final var secureCookie = secureResponse.getHeader("Set-Cookie");
        assertNotNull(secureCookie);
        assertTrue(secureCookie.contains("Secure"));
        assertTrue(secureCookie.contains("HttpOnly"));
        assertTrue(secureCookie.contains("SameSite=Lax"));

        properties.setCookieSecure(false);
        final var localResponse = new MockHttpServletResponse();
        configuration.cookieSerializer(properties).writeCookieValue(
                new CookieValue(new MockHttpServletRequest(), localResponse, "session"));
        final var localCookie = localResponse.getHeader("Set-Cookie");
        assertNotNull(localCookie);
        assertFalse(localCookie.contains("Secure"));
        assertTrue(localCookie.contains("HttpOnly"));
        assertTrue(localCookie.contains("SameSite=Lax"));
    }
}
