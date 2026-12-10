package com.example.event.job;

import com.example.event.repository.ConsumerIdempotencyRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class IdempotencyCleanupJob {

    private static final int CLEANUP_CHUNK_SIZE = 500;
    private static final long CLEANUP_SLEEP_MS = 50L;

    private final ConsumerIdempotencyRepository consumerIdempotencyRepository;

    @Value("${app.cleanup.idempotency-retention-days:7}")
    private int retentionDaysAfterExpiry = 7;

    /**
     * Dọn dẹp các bản ghi idempotency đã hết hạn quá X ngày (mặc định 7 ngày sau expires_at) lúc 02:30 sáng mỗi ngày.
     * Xóa theo từng chunk nhỏ (500 bản ghi/lần) để tránh khóa bảng và nghẽn I/O MySQL.
     */
    @Scheduled(cron = "0 30 2 * * ?")
    @SchedulerLock(
            name = "idempotencyCleanupJob",
            lockAtMostFor = "PT2H",
            lockAtLeastFor = "PT1M"
    )
    public void cleanupExpiredIdempotencyRecords() {
        int retentionDays = Math.max(0, retentionDaysAfterExpiry);
        int totalDeleted = 0;

        log.info("[IDEMPOTENCY-CLEANUP] Bắt đầu dọn dẹp các bản ghi idempotency đã hết hạn quá {} ngày", retentionDays);

        while (true) {
            List<String> idsToDelete = consumerIdempotencyRepository
                    .findExpiredIdsBeforeRetentionDays(retentionDays, CLEANUP_CHUNK_SIZE);
            if (idsToDelete == null || idsToDelete.isEmpty()) {
                break;
            }

            try {
                int deletedCount = consumerIdempotencyRepository.deleteByIds(idsToDelete);
                totalDeleted += deletedCount;
                log.debug("[IDEMPOTENCY-CLEANUP] Đã xóa batch {} bản ghi (tổng: {})", deletedCount, totalDeleted);

                if (idsToDelete.size() >= CLEANUP_CHUNK_SIZE) {
                    Thread.sleep(CLEANUP_SLEEP_MS);
                }
            } catch (InterruptedException e) {
                log.warn("[IDEMPOTENCY-CLEANUP] Job bị gián đoạn: {}", e.getMessage());
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                log.error("[IDEMPOTENCY-CLEANUP] Lỗi khi xóa batch idempotency: {}", e.getMessage(), e);
                break;
            }
        }

        if (totalDeleted > 0) {
            log.info("[IDEMPOTENCY-CLEANUP] Hoàn tất dọn dẹp. Tổng số bản ghi idempotency đã xóa: {}", totalDeleted);
        }
    }
}
