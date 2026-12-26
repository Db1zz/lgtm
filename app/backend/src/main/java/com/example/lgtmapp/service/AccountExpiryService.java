package com.example.lgtmapp.service;

import com.example.lgtmapp.persistence.AccountRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;

@Slf4j
@Service
@RequiredArgsConstructor
public class AccountExpiryService {
    private final AccountRepository accounts;
    private final Clock clock;
    private final KeycloakAdminService keycloak;
    private final TransactionTemplate transactions;

    @Scheduled(fixedDelayString = "${auth.expiry-check-interval:1h}", initialDelayString = "1m")
    public void expireAccounts() {
        accounts.deleteExpiredGuests(Timestamp.from(clock.instant().minus(Duration.ofHours(2))));
        final var cutoff = LocalDate.now(clock.withZone(ZoneOffset.UTC)).minusDays(365);
        final var candidates = accounts.findExpiredAccountIds(cutoff);
        for (final var id : candidates) {
            try {
                transactions.executeWithoutResult(status -> {
                    accounts.lockExpiredAccount(id, cutoff).ifPresent(account -> {
                        keycloak.deleteUser(account.subject());
                        accounts.deleteById(id);
                    });
                });
            } catch (final RuntimeException e) {
                log.warn("Could not expire account {}; will retry", id, e);
            }
        }
    }
}
