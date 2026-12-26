package com.example.lgtmapp.persistence;

import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AccountRepository extends CrudRepository<AccountEntity, UUID> {
    @Modifying
    @Query("""
            INSERT INTO app_account (id, username, keycloak_subject, last_login_date)
            VALUES (:id, :username, :subject, :today) ON CONFLICT (keycloak_subject) DO NOTHING
            """)
    int insertRegistered(@Param("id") UUID id, @Param("username") String username,
                         @Param("subject") String subject, @Param("today") LocalDate today);

    @Query("SELECT * FROM app_account WHERE id = :id FOR UPDATE")
    Optional<AccountEntity> lockById(@Param("id") UUID id);

    @Query("SELECT * FROM app_account WHERE keycloak_subject = :subject FOR UPDATE")
    Optional<AccountEntity> lockBySubject(@Param("subject") String subject);

    @Modifying
    @Query("DELETE FROM app_account WHERE id = :id AND guest_last_active <= :cutoff")
    int deleteExpiredGuest(@Param("id") UUID id, @Param("cutoff") Timestamp cutoff);

    @Modifying
    @Query("UPDATE app_account SET guest_last_active = :now WHERE id = :id AND guest_last_active > :cutoff")
    int touchGuest(@Param("id") UUID id, @Param("now") Timestamp now, @Param("cutoff") Timestamp cutoff);

    @Modifying
    @Query("UPDATE app_account SET last_login_date = :today WHERE id = :id AND last_login_date < :today")
    int updateLoginDate(@Param("id") UUID id, @Param("today") LocalDate today);

    @Modifying
    @Query("DELETE FROM app_account WHERE keycloak_subject IS NULL AND guest_last_active <= :cutoff")
    int deleteExpiredGuests(@Param("cutoff") Timestamp cutoff);

    @Query("SELECT id FROM app_account WHERE keycloak_subject IS NOT NULL AND last_login_date <= :cutoff")
    List<UUID> findExpiredAccountIds(@Param("cutoff") LocalDate cutoff);

    @Query("SELECT * FROM app_account WHERE id = :id AND last_login_date <= :cutoff FOR UPDATE")
    Optional<AccountEntity> lockExpiredAccount(@Param("id") UUID id, @Param("cutoff") LocalDate cutoff);
}
