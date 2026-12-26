package com.example.lgtmapp.controller;

import com.example.lgtmapp.service.AccountService;
import com.example.lgtmapp.properties.AuthProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {
    private static final String[] ADJECTIVES = {"Cosmic", "Mighty", "Clever", "Pixel", "Swift", "Lunar", "Neon"};
    private static final String[] NOUNS = {"Panda", "Falcon", "Otter", "Comet", "Ninja", "Dragon", "Fox"};
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AccountService accounts;
    private final AuthProperties properties;

    public record UserView(String username, boolean guest) {}
    public record SessionView(UserView user, String csrfToken, boolean googleEnabled) {}
    public record GuestRequest(String username) {}
    public record SuggestedName(String username) {}

    @GetMapping("/session")
    public SessionView session(final HttpSession session, final CsrfToken csrf) {
        final var account = accounts.current(session);
        return new SessionView(account == null ? null : new UserView(account.username(), account.guest()),
                csrf.getToken(), properties.isGoogleEnabled());
    }

    @GetMapping("/suggest-name")
    public SuggestedName suggestName() {
        return new SuggestedName(ADJECTIVES[RANDOM.nextInt(ADJECTIVES.length)]
                + NOUNS[RANDOM.nextInt(NOUNS.length)] + RANDOM.nextInt(1000));
    }

    @PostMapping("/guest")
    public UserView createGuest(@RequestBody final GuestRequest request, final HttpServletRequest servletRequest) {
        final var session = servletRequest.getSession();
        if (accounts.current(session) != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An account is already active.");
        }
        try {
            final var account = accounts.createGuest(request.username());
            servletRequest.changeSessionId();
            session.setAttribute(AccountService.SESSION_ACCOUNT, account.id());
            return new UserView(account.username(), true);
        } catch (final IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    @PostMapping("/activity")
    public void activity(final HttpSession session) {
        final var account = accounts.current(session);
        if (account == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Your session has expired.");
        }
        if (!accounts.touchGuest(account)) {
            session.removeAttribute(AccountService.SESSION_ACCOUNT);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Your session has expired.");
        }
    }
}
