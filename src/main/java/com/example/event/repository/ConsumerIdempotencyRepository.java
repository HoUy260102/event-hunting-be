package com.example.event.repository;

import com.example.event.entity.ConsumerIdempotency;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Repository
public interface ConsumerIdempotencyRepository extends JpaRepository<ConsumerIdempotency, String> {

    @Transactional
    @Modifying
    @Query(value = """
            INSERT IGNORE INTO consumer_idempotency (
                id, consumer_group, idempotency_key, status, lock_token,
                locked_until, expires_at, completed_at, created_at, updated_at
            ) VALUES (
                :id, :consumerGroup, :idempotencyKey, 'COMPLETED', NULL,
                NOW(6), DATE_ADD(NOW(6), INTERVAL :ttlSeconds SECOND), NOW(6), NOW(6), NOW(6)
            )
            """, nativeQuery = true)
    int insertIgnoreCompleted(
            @Param("id") String id,
            @Param("consumerGroup") String consumerGroup,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("ttlSeconds") long ttlSeconds
    );

    @Transactional
    @Modifying
    @Query(value = """
            INSERT IGNORE INTO consumer_idempotency (
                id, consumer_group, idempotency_key, status, lock_token,
                locked_until, expires_at, created_at, updated_at
            ) VALUES (
                :id, :consumerGroup, :idempotencyKey, 'PROCESSING', :lockToken,
                DATE_ADD(NOW(6), INTERVAL :lockSeconds SECOND),
                DATE_ADD(NOW(6), INTERVAL :ttlSeconds SECOND),
                NOW(6), NOW(6)
            )
            """, nativeQuery = true)
    int insertIgnoreProcessing(
            @Param("id") String id,
            @Param("consumerGroup") String consumerGroup,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("lockToken") String lockToken,
            @Param("lockSeconds") long lockSeconds,
            @Param("ttlSeconds") long ttlSeconds
    );

    @Transactional
    @Modifying
    @Query(value = """
            UPDATE consumer_idempotency
            SET status = 'PROCESSING',
                lock_token = :newLockToken,
                locked_until = DATE_ADD(NOW(6), INTERVAL :lockSeconds SECOND),
                expires_at = DATE_ADD(NOW(6), INTERVAL :ttlSeconds SECOND),
                updated_at = NOW(6)
            WHERE consumer_group = :consumerGroup
              AND idempotency_key = :idempotencyKey
              AND status = 'PROCESSING'
              AND locked_until <= NOW(6)
            """, nativeQuery = true)
    int takeoverStaleLock(
            @Param("consumerGroup") String consumerGroup,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("newLockToken") String newLockToken,
            @Param("lockSeconds") long lockSeconds,
            @Param("ttlSeconds") long ttlSeconds
    );

    Optional<ConsumerIdempotency> findByConsumerGroupAndIdempotencyKey(
            String consumerGroup,
            String idempotencyKey
    );

    @Transactional
    @Modifying
    @Query(value = """
            UPDATE consumer_idempotency
            SET status = 'COMPLETED',
                completed_at = NOW(6),
                expires_at = DATE_ADD(NOW(6), INTERVAL :ttlSeconds SECOND),
                updated_at = NOW(6)
            WHERE consumer_group = :consumerGroup
              AND idempotency_key = :idempotencyKey
              AND status = 'PROCESSING'
              AND lock_token = :lockToken
            """, nativeQuery = true)
    int markCompleted(
            @Param("consumerGroup") String consumerGroup,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("lockToken") String lockToken,
            @Param("ttlSeconds") long ttlSeconds
    );

    @Transactional
    @Modifying
    @Query(value = """
            DELETE FROM consumer_idempotency
            WHERE consumer_group = :consumerGroup
              AND idempotency_key = :idempotencyKey
              AND status = 'PROCESSING'
              AND lock_token = :lockToken
            """, nativeQuery = true)
    int releaseLock(
            @Param("consumerGroup") String consumerGroup,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("lockToken") String lockToken
    );

    @Query(value = """
            SELECT id
            FROM consumer_idempotency
            WHERE expires_at < DATE_SUB(NOW(6), INTERVAL :retentionDays DAY)
            ORDER BY expires_at ASC
            LIMIT :limit
            """, nativeQuery = true)
    List<String> findExpiredIdsBeforeRetentionDays(
            @Param("retentionDays") int retentionDays,
            @Param("limit") int limit
    );

    @Transactional
    @Modifying
    @Query("DELETE FROM ConsumerIdempotency c WHERE c.id IN :ids")
    int deleteByIds(@Param("ids") List<String> ids);
}
