package com.example.lgtmapp.persistence;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Column;
import org.springframework.data.relational.core.mapping.Table;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Table("app_account")
public record AccountEntity(
        @Id UUID id,
        String username,
        @Column("keycloak_subject") String subject,
        @Column("guest_last_active") Instant guestLastActive,
        @Column("last_login_date") LocalDate lastLoginDate
) {}
