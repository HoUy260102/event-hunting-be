package com.example.event.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Định nghĩa danh sách Kafka Topic và Consumer Group dùng trong hệ thống.
 * Mỗi topic chính được cấu hình 3 partition để phân tải xử lý theo message key.
 */
@Configuration
public class KafkaTopicConfig {

    public static final String HEADER_OUTBOX_ID = "X-Outbox-Id";

    public static final String EVENT_SEARCH_SYNC_TOPIC = "event.search-sync-topic";
    public static final String EVENT_SEARCH_SYNC_GROUP = "event-search-sync-consumer-group";

    public static final String AUTH_VERIFY_EMAIL_TOPIC = "auth.verify-email-topic";
    public static final String AUTH_VERIFY_EMAIL_GROUP = "auth-verify-email-consumer-group";

    public static final String AUTH_FORGOT_PASSWORD_EMAIL_TOPIC = "auth.forgot-password-email-topic";
    public static final String AUTH_FORGOT_PASSWORD_EMAIL_GROUP = "auth-forgot-password-email-consumer-group";

    public static final String RESERVATION_INVENTORY_TOPIC = "reservation.inventory-topic";
    public static final String RESERVATION_INVENTORY_GROUP = "reservation-inventory-consumer-group";

    public static final String RESERVATION_TIMEOUT_TOPIC = "reservation.timeout-topic";
    public static final String RESERVATION_TIMEOUT_GROUP = "reservation-timeout-consumer-group";

    public static final String TICKET_EMAIL_TOPIC = "ticket.email-topic";
    public static final String TICKET_EMAIL_GROUP = "ticket-email-consumer-group";

    private static final int DEFAULT_PARTITIONS = 3;
    private static final int DEFAULT_REPLICAS = 1;

    @Bean
    public NewTopic eventSearchSyncTopic() {
        return buildTopic(EVENT_SEARCH_SYNC_TOPIC);
    }

    @Bean
    public NewTopic authVerifyEmailTopic() {
        return buildTopic(AUTH_VERIFY_EMAIL_TOPIC);
    }

    @Bean
    public NewTopic authForgotPasswordEmailTopic() {
        return buildTopic(AUTH_FORGOT_PASSWORD_EMAIL_TOPIC);
    }

    @Bean
    public NewTopic reservationInventoryTopic() {
        return buildTopic(RESERVATION_INVENTORY_TOPIC);
    }

    @Bean
    public NewTopic reservationTimeoutTopic() {
        return buildTopic(RESERVATION_TIMEOUT_TOPIC);
    }

    @Bean
    public NewTopic ticketEmailTopic() {
        return buildTopic(TICKET_EMAIL_TOPIC);
    }

    private NewTopic buildTopic(String name) {
        return TopicBuilder.name(name)
                .partitions(DEFAULT_PARTITIONS)
                .replicas(DEFAULT_REPLICAS)
                .build();
    }
}
