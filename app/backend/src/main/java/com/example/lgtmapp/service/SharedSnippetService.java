package com.example.lgtmapp.service;

import com.example.lgtmapp.persistence.SharedSnippetEntity;
import com.example.lgtmapp.persistence.SharedSnippetRepository;
import com.example.lgtmapp.dto.CodeExecuteResponse;
import com.example.lgtmapp.dto.IpfsLink;
import com.example.lgtmapp.service.AccountService.Account;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@Service
@RequiredArgsConstructor
public class SharedSnippetService {
    private static final Set<String> SORTS = Set.of("newest", "oldest", "username", "username-desc", "cid", "cid-desc");
    private final SharedSnippetRepository snippets;
    private final IpfsService ipfs;
    private final Clock clock;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ExecutionTelemetry telemetry;
    private Instant lastImport = Instant.EPOCH;

    public record Summary(UUID id, String cid, Instant savedAt, String username, Boolean guest, boolean owned) {}
    public record Page(List<Summary> items, long total, int page, int pageSize) {}
    public record Snippet(UUID id, String cid, String code, String output, String gatewayUrl) {}

    public CodeExecuteResponse publish(final Account owner, final String code, final String output) {
        final var published = new AtomicReference<IpfsLink>();
        final var publishing = new AtomicBoolean();
        try {
            return Objects.requireNonNull(transactions.execute(status -> {
                lockPins();
                publishing.set(true);
                final var upload = telemetry.startSpan("ipfs.upload");
                final IpfsLink link;
                final var uploadScope = upload.makeCurrent();
                try (uploadScope) {
                    log.info("IPFS upload started");
                    try {
                        link = ipfs.publish(code, output);
                        upload.setAttribute("ipfs.cid", link.cid());
                        log.info("IPFS upload finished");
                    } catch (final RuntimeException e) {
                        telemetry.failed(upload, e);
                        log.warn("IPFS upload failed: {}", e.getClass().getSimpleName());
                        throw e;
                    }
                } finally {
                    upload.end();
                }
                published.set(link);
                snippets.save(new SharedSnippetEntity(null, owner.id(), link.cid(), clock.instant(), false));
                return new CodeExecuteResponse(output, link.cid(), link.gatewayUrl(), null);
            }));
        } catch (final RuntimeException e) {
            final var link = published.get();
            if (link == null) {
                if (!publishing.get()) throw e;
                log.warn("IPFS upload failed", e);
                return new CodeExecuteResponse(output, null, null, "Could not upload the execution to IPFS.");
            }
            log.warn("IPFS upload succeeded but saving share history failed", e);
            return new CodeExecuteResponse(output, link.cid(), link.gatewayUrl(),
                    "The code was published, but could not be saved to your history.");
        }
    }

    public synchronized void importExistingPins() {
        if (lastImport.isAfter(clock.instant().minusSeconds(60))) return;
        transactions.executeWithoutResult(status -> {
            lockPins();
            for (final var cid : ipfs.pinnedSnippets()) {
                snippets.importIfMissing(UUID.randomUUID(), cid);
            }
        });
        lastImport = clock.instant();
    }

    public boolean delete(final Account owner, final UUID id) {
        final var unpinAttempt = new AtomicReference<String>();
        try {
            return Boolean.TRUE.equals(transactions.execute(status -> {
                lockPins();
                final var entry = snippets.lockOwned(id, owner.id()).orElse(null);
                if (entry == null) return false;
                snippets.deleteById(id);
                if (!snippets.existsByCid(entry.cid())) {
                    unpinAttempt.set(entry.cid());
                    ipfs.unpin(entry.cid());
                }
                return true;
            }));
        } catch (final RuntimeException e) {
            final var cid = unpinAttempt.get();
            if (cid != null) {
                try {
                    transactions.executeWithoutResult(status -> {
                        lockPins();
                        if (snippets.existsByCid(cid)) ipfs.pin(cid);
                    });
                } catch (final RuntimeException recoveryError) {
                    log.error("Could not restore the IPFS pin for {} after a failed deletion", cid, recoveryError);
                    e.addSuppressed(recoveryError);
                }
            }
            throw e;
        }
    }

    private void lockPins() {
        // Coordinate pin changes and history updates across backend instances.
        jdbc.execute("SELECT pg_advisory_xact_lock(5276247040461389825)");
    }

    public Page list(final Account account, final boolean mine, final int page, final int pageSize,
                     final String sort, final String cid, final LocalDate from, final LocalDate to) {
        if (page < 0 || pageSize < 1 || pageSize > 100 || page > Integer.MAX_VALUE / pageSize) {
            throw new IllegalArgumentException("Invalid page or page size.");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("The start date must not be after the end date.");
        }
        if (!SORTS.contains(sort)) throw new IllegalArgumentException("Invalid sort order.");
        if (mine && account == null) return new Page(List.of(), 0, page, pageSize);
        final String cidFilter;
        if (cid != null && !cid.isBlank()) {
            if (!cid.matches("[A-Za-z0-9]{1,128}")) throw new IllegalArgumentException("Invalid CID filter.");
            cidFilter = "%" + cid.toLowerCase(Locale.ROOT) + "%";
        } else {
            cidFilter = "";
        }
        final var ownerId = account == null ? null : account.id();
        final var fromDate = from == null ? null : Timestamp.from(from.atStartOfDay(ZoneOffset.UTC).toInstant());
        final var toDate = to == null ? null : Timestamp.from(to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant());
        final var total = snippets.countFiltered(mine, ownerId, cidFilter, fromDate, toDate);
        final var entries = snippets.findFiltered(mine, ownerId, cidFilter, fromDate, toDate, sort,
                pageSize, page * pageSize).stream().map(row -> new Summary(row.id(), row.cid(), row.savedAt(),
                row.username(), row.ownerId() == null ? null : row.subject() == null,
                account != null && account.id().equals(row.ownerId()))).toList();
        return new Page(entries, total, page, pageSize);
    }

    public Snippet get(final UUID id) {
        final var entry = snippets.findById(id).orElse(null);
        if (entry == null) return null;
        final var cid = entry.cid();
        return new Snippet(id, cid, ipfs.readFile(cid, "main.cpp"), ipfs.readFile(cid, "output.txt"),
                ipfs.gatewayUrl(cid));
    }
}
