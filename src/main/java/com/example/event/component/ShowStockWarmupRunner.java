package com.example.event.component;

import com.example.event.service.ShowService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ShowStockWarmupRunner implements ApplicationRunner {

    private final ShowService showService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            // log.info("[SHOW-WARMUP] Bắt đầu đồng bộ tồn kho các suất diễn đang hoạt động
            // từ DB lên Redis...");
            // int syncedCount = showService.syncAllActiveShowsStockToRedis();
            // log.info("[SHOW-WARMUP] Hoàn tất đồng bộ tồn kho cho {} suất diễn lên
            // Redis.", syncedCount);
        } catch (Exception e) {
            log.error("[SHOW-WARMUP] Lỗi khi đồng bộ tồn kho suất diễn lúc khởi động: {}", e.getMessage(), e);
        }
    }
}
