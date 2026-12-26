package com.example.lgtmapp;

import com.example.lgtmapp.service.AccountExpiryService;
import com.example.lgtmapp.service.AccountService;
import com.example.lgtmapp.service.IpfsService;
import com.example.lgtmapp.service.KeycloakAdminService;
import com.example.lgtmapp.service.SharedSnippetService;
import com.example.lgtmapp.dto.IpfsLink;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "ACCOUNT_TEST_DATABASE_URL", matches = ".+")
@SpringBootTest(properties = {"auth.google-client-id=", "auth.google-client-secret="})
class AccountLifecycleTests {
    @Autowired private AccountService accounts;
    @Autowired private AccountExpiryService expiry;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SharedSnippetService snippets;
    @MockitoBean private KeycloakAdminService keycloak;
    @MockitoBean private IpfsService ipfs;
    @MockitoBean private Clock clock;
    private final ArrayList<UUID> accountIds = new ArrayList<>();
    private final ArrayList<UUID> shareIds = new ArrayList<>();
    private final Instant start = Instant.parse("2026-01-01T10:00:00Z");

    @DynamicPropertySource
    static void database(final DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("ACCOUNT_TEST_DATABASE_URL"));
    }

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(start);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.withZone(any(ZoneId.class))).thenReturn(clock);
    }

    @AfterEach
    void cleanup() {
        for (final var id : shareIds) jdbc.update("DELETE FROM shared_snippet WHERE id = ?", id);
        for (final var id : accountIds) jdbc.update("DELETE FROM app_account WHERE id = ?", id);
    }

    @Test
    void guestActivityExtendsExpiryAndOldSharesBecomeAnonymous() {
        final var guest = accounts.createGuest("CosmicPanda");
        accountIds.add(guest.id());
        final var share = addShare(guest.id());
        final HttpSession session = new MockHttpSession();
        session.setAttribute(AccountService.SESSION_ACCOUNT, guest.id());

        when(clock.instant()).thenReturn(start.plus(Duration.ofMinutes(119)));
        accounts.touchGuest(accounts.current(session));
        when(clock.instant()).thenReturn(start.plus(Duration.ofMinutes(120)));
        assertNotNull(accounts.current(session));
        when(clock.instant()).thenReturn(start.plus(Duration.ofMinutes(239)));
        assertFalse(accounts.touchGuest(guest));
        assertNull(accounts.current(session));
        assertNull(jdbc.queryForObject("SELECT owner_id FROM shared_snippet WHERE id = ?", UUID.class, share));
    }

    @Test
    void transfersGuestSharesOnGoogleSignInAndTracksLoginByDay() {
        final var guest = accounts.createGuest("CosmicPanda");
        accountIds.add(guest.id());
        final var share = addShare(guest.id());
        final var subject = "test-" + UUID.randomUUID();

        final var registered = accounts.signIn(subject, "Example User", guest.id());
        accountIds.add(registered.id());
        assertEquals(registered.id(),
                jdbc.queryForObject("SELECT owner_id FROM shared_snippet WHERE id = ?", UUID.class, share));
        assertNull(accounts.find(guest.id()));
        accounts.signIn(subject, "Example User", null);
        assertEquals(LocalDate.of(2026, 1, 1), accounts.find(registered.id()).lastLoginDate());
        when(clock.instant()).thenReturn(start.plus(Duration.ofDays(1)));
        accounts.signIn(subject, "Example User", null);
        assertEquals(LocalDate.of(2026, 1, 2), accounts.find(registered.id()).lastLoginDate());
        verify(keycloak, times(3)).requireGoogleIdentity(subject);
    }

    @Test
    void expiresRegisteredAccountsAfter365DaysAndAnonymizesShares() {
        final var subject = "test-" + UUID.randomUUID();
        final var registered = accounts.signIn(subject, "Example User", null);
        accountIds.add(registered.id());
        final var share = addShare(registered.id());

        when(clock.instant()).thenReturn(start.plus(Duration.ofDays(364)));
        expiry.expireAccounts();
        assertNotNull(accounts.find(registered.id()));
        when(clock.instant()).thenReturn(start.plus(Duration.ofDays(365)));
        expiry.expireAccounts();

        assertNull(accounts.find(registered.id()));
        assertNull(jdbc.queryForObject("SELECT owner_id FROM shared_snippet WHERE id = ?", UUID.class, share));
        verify(keycloak).deleteUser(subject);
    }

    @Test
    void rejectsUnsafeGuestNames() {
        assertThrows(IllegalArgumentException.class, () -> accounts.createGuest("<script>"));
        assertThrows(IllegalArgumentException.class, () -> accounts.createGuest("ab"));
    }

    @Test
    void filtersAndPaginatesPublicHistoryWithOwnedEntriesFirst() {
        final var owner = accounts.createGuest("CosmicPanda");
        final var other = accounts.createGuest("SwiftOtter");
        accountIds.add(owner.id());
        accountIds.add(other.id());
        final var prefix = "test" + UUID.randomUUID().toString().replace("-", "");
        final var owned = addShare(owner.id(), prefix + "A", Instant.parse("2026-01-01T10:00:00Z"));
        final var newer = addShare(other.id(), prefix + "B", Instant.parse("2026-01-02T10:00:00Z"));
        final var older = addShare(other.id(), prefix + "C", Instant.parse("2025-12-31T10:00:00Z"));

        final var first = snippets.list(owner, false, 0, 1, "newest", prefix, null, null);
        assertEquals(3, first.total());
        assertEquals(owned, first.items().getFirst().id());
        assertTrue(first.items().getFirst().owned());
        assertEquals(newer, snippets.list(owner, false, 1, 1, "newest", prefix, null, null).items().getFirst().id());
        assertEquals(older, snippets.list(owner, false, 2, 1, "newest", prefix, null, null).items().getFirst().id());
        assertEquals(1, snippets.list(owner, true, 0, 10, "newest", prefix, null, null).total());
        assertEquals(3, snippets.list(null, false, 0, 10, "cid", prefix, null, null).total());
        assertEquals(older, snippets.list(null, false, 0, 10, "oldest", prefix, null, null).items().getFirst().id());
        assertEquals(older, snippets.list(null, false, 0, 10, "cid-desc", prefix, null, null).items().getFirst().id());
        assertEquals(newer, snippets.list(owner, false, 0, 10, "newest", prefix,
                LocalDate.of(2026, 1, 2), LocalDate.of(2026, 1, 2)).items().getFirst().id());
        assertThrows(IllegalArgumentException.class,
                () -> snippets.list(owner, false, 0, 101, "newest", prefix, null, null));
    }

    @Test
    void retainsAccountWhenIdentityProviderDeletionFails() {
        final var subject = "test-" + UUID.randomUUID();
        final var registered = accounts.signIn(subject, "Example User", null);
        accountIds.add(registered.id());
        final var share = addShare(registered.id());
        doThrow(new IllegalStateException("synthetic failure")).when(keycloak).deleteUser(subject);

        when(clock.instant()).thenReturn(start.plus(Duration.ofDays(365)));
        expiry.expireAccounts();

        assertNotNull(accounts.find(registered.id()));
        assertEquals(registered.id(),
                jdbc.queryForObject("SELECT owner_id FROM shared_snippet WHERE id = ?", UUID.class, share));
    }

    @Test
    void importsLegacyPinsAndRetrievesSavedSnippetsWithoutDuplicateHistory() {
        final var owner = accounts.createGuest("CosmicPanda");
        accountIds.add(owner.id());
        final var cid = "test" + UUID.randomUUID().toString().replace("-", "");
        when(ipfs.pinnedSnippets()).thenReturn(Set.of(cid));
        snippets.importExistingPins();
        final var imported = Objects.requireNonNull(
                jdbc.queryForObject("SELECT id FROM shared_snippet WHERE cid = ?", UUID.class, cid));
        shareIds.add(imported);
        assertNull(snippets.list(null, false, 0, 10, "newest", cid, null, null).items().getFirst().savedAt());

        when(ipfs.publish("saved code", "saved output"))
                .thenReturn(new IpfsLink(cid, "https://gateway.test/ipfs/" + cid));
        snippets.publish(owner, "saved code", "saved output");
        final var saved = Objects.requireNonNull(jdbc.queryForObject(
                "SELECT id FROM shared_snippet WHERE cid = ? AND NOT imported", UUID.class, cid));
        shareIds.add(saved);
        when(ipfs.readFile(cid, "main.cpp")).thenReturn("saved code");
        when(ipfs.readFile(cid, "output.txt")).thenReturn("saved output");
        when(ipfs.gatewayUrl(cid)).thenReturn("https://gateway.test/ipfs/" + cid);
        assertEquals(1, snippets.list(null, false, 0, 10, "newest", cid, null, null).total());
        assertEquals("saved code", snippets.get(saved).code());
        assertEquals("saved output", snippets.get(saved).output());
    }

    @Test
    void onlyOwnerCanDeleteAndSharedCidsStayPinnedUntilTheLastEntry() {
        final var owner = accounts.createGuest("CosmicPanda");
        final var other = accounts.createGuest("SwiftOtter");
        accountIds.add(owner.id());
        accountIds.add(other.id());
        final var cid = "test" + UUID.randomUUID().toString().replace("-", "");
        final var first = addShare(owner.id(), cid, start);
        final var second = addShare(other.id(), cid, start);

        assertFalse(snippets.delete(other, first));
        verify(ipfs, never()).unpin(any());
        assertTrue(snippets.delete(owner, first));
        verify(ipfs, never()).unpin(any());
        assertNotNull(snippets.get(second));
        assertTrue(snippets.delete(other, second));
        verify(ipfs).unpin(cid);
        assertNull(snippets.get(second));
    }

    @Test
    void importedReferenceKeepsThePinAfterOwnerDeletes() {
        final var owner = accounts.createGuest("CosmicPanda");
        accountIds.add(owner.id());
        final var cid = "test" + UUID.randomUUID().toString().replace("-", "");
        final var imported = UUID.randomUUID();
        shareIds.add(imported);
        jdbc.update("INSERT INTO shared_snippet (id, cid, imported) VALUES (?, ?, true)", imported, cid);
        final var owned = addShare(owner.id(), cid, start);

        assertTrue(snippets.delete(owner, owned));
        verify(ipfs, never()).unpin(cid);
        assertNotNull(snippets.get(imported));
    }

    @Test
    void failedUnpinRollsBackDeletionAndRestoresThePin() {
        final var owner = accounts.createGuest("CosmicPanda");
        accountIds.add(owner.id());
        final var cid = "test" + UUID.randomUUID().toString().replace("-", "");
        final var share = addShare(owner.id(), cid, start);
        doThrow(new IllegalStateException("synthetic pin failure")).when(ipfs).unpin(cid);

        assertThrows(IllegalStateException.class, () -> snippets.delete(owner, share));
        assertNotNull(snippets.get(share));
        verify(ipfs).pin(cid);
    }

    @Test
    void reportsPublicationFailuresWithoutLosingExecutionOutput() {
        final var owner = accounts.createGuest("CosmicPanda");
        accountIds.add(owner.id());
        when(ipfs.publish("code", "output")).thenThrow(new IllegalStateException("synthetic upload failure"));

        final var result = snippets.publish(owner, "code", "output");

        assertEquals("output", result.output());
        assertNull(result.cid());
        assertEquals("Could not upload the execution to IPFS.", result.ipfsError());
    }

    @Test
    void returnsPublishedLinkWhenSavingHistoryFails() {
        final var owner = accounts.createGuest("CosmicPanda");
        accountIds.add(owner.id());
        final var cid = "test" + UUID.randomUUID().toString().replace("-", "");
        when(ipfs.publish("code", "output")).thenReturn(new IpfsLink(cid, "http://gateway.test/ipfs/" + cid));
        jdbc.update("DELETE FROM app_account WHERE id = ?", owner.id());

        final var result = snippets.publish(owner, "code", "output");

        assertEquals(cid, result.cid());
        assertEquals("The code was published, but could not be saved to your history.", result.ipfsError());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM shared_snippet WHERE cid = ?", Integer.class, cid));
    }

    @Test
    void publishingWaitsForDeletionToFinishBeforePinningTheSameCid() throws Exception {
        final var owner = accounts.createGuest("CosmicPanda");
        accountIds.add(owner.id());
        final var cid = "test" + UUID.randomUUID().toString().replace("-", "");
        final var share = addShare(owner.id(), cid, start);
        final var unpinStarted = new CountDownLatch(1);
        final var allowUnpin = new CountDownLatch(1);
        final var publishStarted = new CountDownLatch(1);
        doAnswer(invocation -> {
            unpinStarted.countDown();
            assertTrue(allowUnpin.await(10, TimeUnit.SECONDS));
            return null;
        }).when(ipfs).unpin(cid);
        when(ipfs.publish("code", "output")).thenReturn(new IpfsLink(cid, "http://gateway.test/ipfs/" + cid));

        try (final var executor = Executors.newFixedThreadPool(2)) {
            try {
                final var deleting = executor.submit(() -> snippets.delete(owner, share));
                assertTrue(unpinStarted.await(10, TimeUnit.SECONDS));
                final var publishing = executor.submit(() -> {
                    publishStarted.countDown();
                    return snippets.publish(owner, "code", "output");
                });
                assertTrue(publishStarted.await(10, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> publishing.get(300, TimeUnit.MILLISECONDS));
                allowUnpin.countDown();
                assertTrue(deleting.get(10, TimeUnit.SECONDS));
                assertEquals(cid, publishing.get(10, TimeUnit.SECONDS).cid());
                shareIds.add(jdbc.queryForObject("SELECT id FROM shared_snippet WHERE cid = ?", UUID.class, cid));
            } finally {
                allowUnpin.countDown();
            }
        }
        final var order = inOrder(ipfs);
        order.verify(ipfs).unpin(cid);
        order.verify(ipfs).publish("code", "output");
    }

    private UUID addShare(final UUID owner) {
        return addShare(owner, "test" + UUID.randomUUID().toString().replace("-", ""), start);
    }

    private UUID addShare(final UUID owner, final String cid, final Instant savedAt) {
        final var id = UUID.randomUUID();
        shareIds.add(id);
        jdbc.update("INSERT INTO shared_snippet (id, owner_id, cid, saved_at) VALUES (?, ?, ?, ?)",
                id, owner, cid, java.sql.Timestamp.from(savedAt));
        return id;
    }
}
