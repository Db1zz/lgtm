package com.example.lgtmapp.service;

import com.example.lgtmapp.persistence.AccountEntity;
import com.example.lgtmapp.persistence.AccountRepository;
import com.example.lgtmapp.persistence.SharedSnippetRepository;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class AccountService {
    public static final String SESSION_ACCOUNT = AccountService.class.getName() + ".account";
    private static final Duration GUEST_TIMEOUT = Duration.ofHours(2);
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{2,23}");

    private final AccountRepository accountRepository;
    private final SharedSnippetRepository snippetRepository;
    private final Clock clock;
    private final KeycloakAdminService keycloak;

    public record Account(UUID id, String username, String subject, Instant guestLastActive, LocalDate lastLoginDate) {
        public boolean guest() {
            return subject == null;
        }
    }

    public Account current(final HttpSession session) {
        if (session == null || !(session.getAttribute(SESSION_ACCOUNT) instanceof final UUID id)) {
            return null;
        }
        final var account = find(id);
        if (account == null) {
            session.removeAttribute(SESSION_ACCOUNT);
            return null;
        }
        if (!account.guest()) {
            final var authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication == null || !(authentication.getPrincipal() instanceof final OidcUser user)
                    || !account.subject().equals(user.getSubject())) {
                session.removeAttribute(SESSION_ACCOUNT);
                return null;
            }
        }
        final var cutoff = clock.instant().minus(GUEST_TIMEOUT);
        if (account.guest() && !account.guestLastActive().isAfter(cutoff)) {
            final var deleted = accountRepository.deleteExpiredGuest(id, Timestamp.from(cutoff));
            if (deleted == 0) {
                final var refreshed = find(id);
                if (refreshed != null && refreshed.guest() && refreshed.guestLastActive().isAfter(cutoff)) {
                    return refreshed;
                }
            }
            session.removeAttribute(SESSION_ACCOUNT);
            return null;
        }
        return account;
    }

    @Transactional
    public Account createGuest(final String username) {
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw new IllegalArgumentException(
                    "Username must be 3–24 characters, start with a letter, and use only letters, numbers, _ or -.");
        }
        final var now = clock.instant();
        final var saved = accountRepository.save(new AccountEntity(null, username, null, now, null));
        final var id = Objects.requireNonNull(saved.id(), "Guest account ID was not generated.");
        return new Account(id, username, null, now, null);
    }

    @Transactional
    public boolean touchGuest(final Account account) {
        if (account.guest()) {
            final var now = clock.instant();
            return accountRepository.touchGuest(account.id(), Timestamp.from(now),
                    Timestamp.from(now.minus(GUEST_TIMEOUT))) == 1;
        }
        return true;
    }

    @Transactional
    public Account signIn(final String subject, final String name, final UUID guestId) {
        final var existing = accountRepository.lockBySubject(subject).map(AccountService::toAccount).orElse(null);
        keycloak.requireGoogleIdentity(subject);
        final var today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        final Account registered;
        if (existing == null) {
            final var id = UUID.randomUUID();
            accountRepository.insertRegistered(id, safeGoogleName(name), subject, today);
            registered = accountRepository.lockBySubject(subject).map(AccountService::toAccount)
                    .orElseThrow(() -> new IllegalStateException("Could not retrieve the registered account."));
        } else {
            if (existing.lastLoginDate().isBefore(today)) {
                accountRepository.updateLoginDate(existing.id(), today);
            }
            registered = existing;
        }
        if (guestId != null) {
            final var guest = accountRepository.lockById(guestId).map(AccountService::toAccount).orElse(null);
            if (guest != null && guest.guest()
                    && guest.guestLastActive().isAfter(clock.instant().minus(GUEST_TIMEOUT))) {
                snippetRepository.transfer(guestId, registered.id());
                accountRepository.deleteById(guestId);
            }
        }
        return registered;
    }

    public Account find(final UUID id) {
        return accountRepository.findById(id).map(AccountService::toAccount).orElse(null);
    }

    private static Account toAccount(final AccountEntity entity) {
        return new Account(entity.id(), entity.username(), entity.subject(), entity.guestLastActive(),
                entity.lastLoginDate());
    }

    private static String safeGoogleName(final String name) {
        final var filtered = name == null ? "" : name.replaceAll("[^A-Za-z0-9_-]", "");
        final var prefixed = filtered.isEmpty() || !Character.isLetter(filtered.charAt(0)) ? "User" + filtered : filtered;
        return prefixed.length() < 3 ? "User" + prefixed : prefixed.substring(0, Math.min(24, prefixed.length()));
    }
}
