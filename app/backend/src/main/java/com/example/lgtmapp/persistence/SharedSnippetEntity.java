package com.example.lgtmapp.persistence;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

import java.time.Instant;
import java.util.UUID;

@Table("shared_snippet")
public record SharedSnippetEntity(
        @Id UUID id,
        @Column("owner_id") UUID ownerId,
        String cid,
        @Column("saved_at") Instant savedAt,
        boolean imported
) {}
