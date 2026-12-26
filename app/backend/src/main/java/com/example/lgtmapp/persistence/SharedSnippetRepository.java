package com.example.lgtmapp.persistence;

import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SharedSnippetRepository extends CrudRepository<SharedSnippetEntity, UUID> {
    String FILTERS = """
             FROM shared_snippet s LEFT JOIN app_account a ON a.id = s.owner_id
             WHERE (NOT s.imported OR NOT EXISTS (
                 SELECT 1 FROM shared_snippet newer WHERE newer.cid = s.cid AND NOT newer.imported))
             AND (NOT :mine OR s.owner_id = :owner)
             AND (:cid = '' OR LOWER(s.cid) LIKE :cid)
             AND (CAST(:fromDate AS timestamptz) IS NULL OR s.saved_at >= :fromDate)
             AND (CAST(:toDate AS timestamptz) IS NULL OR s.saved_at < :toDate)
            """;

    record SummaryRow(UUID id, String cid, @Column("saved_at") Instant savedAt,
                      @Column("owner_id") UUID ownerId, String username,
                      @Column("keycloak_subject") String subject) {}

    @Modifying
    @Query("""
            INSERT INTO shared_snippet (id, cid, imported)
            SELECT :id, :cid, TRUE WHERE NOT EXISTS (SELECT 1 FROM shared_snippet WHERE cid = :cid)
            ON CONFLICT DO NOTHING
            """)
    int importIfMissing(@Param("id") UUID id, @Param("cid") String cid);

    @Query("SELECT * FROM shared_snippet WHERE id = :id AND owner_id = :owner FOR UPDATE")
    Optional<SharedSnippetEntity> lockOwned(@Param("id") UUID id, @Param("owner") UUID owner);

    @Query("SELECT EXISTS (SELECT 1 FROM shared_snippet WHERE cid = :cid)")
    boolean existsByCid(@Param("cid") String cid);

    @Modifying
    @Query("UPDATE shared_snippet SET owner_id = :newOwner WHERE owner_id = :oldOwner")
    int transfer(@Param("oldOwner") UUID oldOwner, @Param("newOwner") UUID newOwner);

    @Query("SELECT COUNT(*) " + FILTERS)
    long countFiltered(@Param("mine") boolean mine, @Param("owner") UUID owner, @Param("cid") String cid,
                       @Param("fromDate") Timestamp fromDate, @Param("toDate") Timestamp toDate);

    @Query("""
            SELECT s.id, s.cid, s.saved_at, s.owner_id, a.username, a.keycloak_subject
            """ + FILTERS + """
            ORDER BY CASE WHEN NOT :mine AND s.owner_id = :owner THEN 0 ELSE 1 END,
              CASE WHEN :sort = 'newest' THEN s.saved_at END DESC NULLS LAST,
              CASE WHEN :sort = 'oldest' THEN s.saved_at END ASC NULLS LAST,
              CASE WHEN :sort = 'username' THEN a.username END ASC NULLS LAST,
              CASE WHEN :sort = 'username-desc' THEN a.username END DESC NULLS LAST,
              CASE WHEN :sort = 'cid' THEN s.cid END ASC,
              CASE WHEN :sort = 'cid-desc' THEN s.cid END DESC,
              CASE WHEN :sort = 'newest' THEN s.id END DESC,
              s.id ASC
            LIMIT :limit OFFSET :offset
            """)
    List<SummaryRow> findFiltered(@Param("mine") boolean mine, @Param("owner") UUID owner,
                                  @Param("cid") String cid, @Param("fromDate") Timestamp fromDate,
                                  @Param("toDate") Timestamp toDate, @Param("sort") String sort,
                                  @Param("limit") int limit, @Param("offset") int offset);
}
