package com.example.lgtmapp.service;

import com.example.lgtmapp.persistence.SharedSnippetEntity;
import com.example.lgtmapp.persistence.SharedSnippetRepository;
import com.example.lgtmapp.service.AccountService.Account;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SharedSnippetService {
    private static final Set<String> SORTS = Set.of("newest", "oldest", "username", "username-desc", "cid", "cid-desc");
    private final SharedSnippetRepository snippets;
    private final IpfsService ipfs;
    private final Clock clock;
    private Instant lastImport = Instant.EPOCH;

    public record Summary(UUID id, String cid, Instant savedAt, String username, Boolean guest, boolean owned) {}
    public record Page(List<Summary> items, long total, int page, int pageSize) {}
    public record Snippet(UUID id, String cid, String code, String output, String gatewayUrl) {}

    public void save(final Account owner, final String cid) {
        snippets.save(new SharedSnippetEntity(null, owner.id(), cid, clock.instant(), false));
    }

    public synchronized void importExistingPins() {
        if (lastImport.isAfter(clock.instant().minusSeconds(60))) return;
        for (final var cid : ipfs.pinnedSnippets()) {
            snippets.importIfMissing(UUID.randomUUID(), cid);
        }
        lastImport = clock.instant();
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
