package com.example.event.job;

import com.example.event.service.ShowService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class ShowStockWarmupJob {

    private final ShowService showService;

    @Value("${app.warmup.lead-days:1}")
    private int leadDays;

    /**
     * Tác vụ chạy định kỳ lúc 2 giờ sáng hằng ngày để bổ sung các key tồn kho
     * bị thiếu trên Redis (setIfAbsent, không ghi đè key đã có) cho các suất diễn
     * sắp bắt đầu trong 1 ngày tới (hoặc đang diễn ra), phòng trường hợp dual-write
     * lỗi lúc chuyển trạng thái show sang ACTIVE.
     */
    @Scheduled(cron = "${app.warmup.cron:0 0 2 * * ?}")
    @SchedulerLock(
            name = "showStockWarmupJob",
            lockAtMostFor = "PT30M",
            lockAtLeastFor = "PT1M"
    )
    public void warmUpUpcomingShowStock() {
        log.info("[SHOW-WARMUP-JOB] Bắt đầu kiểm tra và warm-up tồn kho Redis cho các suất diễn trong {} ngày tới.",
                leadDays);
        try {
            int restoredKeys = showService.warmUpUpcomingShowsStockToRedis(leadDays);
            log.info("[SHOW-WARMUP-JOB] Hoàn tất warm-up định kỳ. Tổng số key đã bổ sung: {}.", restoredKeys);
        } catch (Exception e) {
            log.error("[SHOW-WARMUP-JOB] Lỗi khi chạy job warm-up tồn kho: {}", e.getMessage(), e);
        }
    }
}
