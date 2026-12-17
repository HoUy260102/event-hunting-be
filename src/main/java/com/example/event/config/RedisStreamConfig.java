package com.example.event.config;

import com.example.event.consumer.AuthForgotPasswordConsumer;
import com.example.event.consumer.AuthVerifyEmailConsumer;
import com.example.event.consumer.EventQdrantConsumer;
import com.example.event.consumer.ReservationInventoryConsumer;
import com.example.event.consumer.TicketEmailConsumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.data.redis.stream.StreamMessageListenerContainer;
import org.springframework.data.redis.stream.StreamMessageListenerContainer.StreamMessageListenerContainerOptions;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

@Slf4j
@Configuration
@RequiredArgsConstructor
public class RedisStreamConfig {

    public static final String STREAM_KEY = "stream:ticket-email";
    public static final String GROUP_NAME = "ticket-email-group";
    public static final String CONSUMER_NAME = "consumer-1";

    public static final String AUTH_STREAM_KEY = "stream:auth-verify-email";
    public static final String AUTH_GROUP_NAME = "auth-verify-email-group";
    public static final String AUTH_CONSUMER_NAME = "auth-verify-consumer-1";

    public static final String FORGOT_PASSWORD_STREAM_KEY = "stream:auth-forgot-password-email";
    public static final String FORGOT_PASSWORD_GROUP_NAME = "auth-forgot-password-email-group";
    public static final String FORGOT_PASSWORD_CONSUMER_NAME = "auth-forgot-consumer-1";

    public static final String EVENT_QDRANT_STREAM_KEY = "stream:event-qdrant-sync";
    public static final String EVENT_QDRANT_GROUP_NAME = "event-qdrant-group";
    public static final String EVENT_QDRANT_CONSUMER_NAME = "event-qdrant-consumer-1";

    public static final String RESERVATION_INVENTORY_STREAM_KEY = "stream:reservation-inventory";
    public static final String RESERVATION_INVENTORY_GROUP_NAME = "reservation-inventory-group";
    public static final String RESERVATION_INVENTORY_CONSUMER_NAME = "reservation-inventory-consumer-1";

    @Bean(destroyMethod = "stop")
    public StreamMessageListenerContainer<String, MapRecord<String, String, String>> ticketStreamContainer(
            RedisConnectionFactory factory) {

        StreamMessageListenerContainerOptions<String, MapRecord<String, String, String>> opts = StreamMessageListenerContainerOptions
                .<String, MapRecord<String, String, String>>builder()
                .pollTimeout(Duration.ofSeconds(5))
                .serializer(new StringRedisSerializer())
                .errorHandler(t -> log.warn("[TICKET-STREAM] Kết nối Redis gián đoạn, đang tự động kết nối lại: {}", t.getMessage()))
                .build();

        return StreamMessageListenerContainer.create(factory, opts);
    }

    @Bean
    public ApplicationRunner ticketStreamInit(
            StringRedisTemplate stringRedisTemplate,
            StreamMessageListenerContainer<String, MapRecord<String, String, String>> ticketStreamContainer,
            TicketEmailConsumer ticketEmailConsumer) {
        return args -> {

            // 1. Đảm bảo khóa stream tồn tại (Redis cần stream trước khi tạo group)
            if (!Boolean.TRUE.equals(stringRedisTemplate.hasKey(STREAM_KEY))) {
                Map<String, String> body = new HashMap<>();
                body.put("_init", "1");
                stringRedisTemplate.opsForStream()
                        .add(STREAM_KEY, body);
                log.info("[TICKET-STREAM] Đã tạo stream '{}'", STREAM_KEY);
            }

            // 2. Tạo consumer group (bỏ qua lỗi BUSYGROUP nếu group đã tồn tại)
            try {
                stringRedisTemplate.opsForStream()
                        .createGroup(STREAM_KEY, ReadOffset.from("0-0"), GROUP_NAME);
                log.info("[TICKET-STREAM] Đã tạo consumer group '{}'", GROUP_NAME);
            } catch (Exception e) {
                log.info("[TICKET-STREAM] Consumer group '{}' đã tồn tại — OK", GROUP_NAME);
            }

            // 3. Đăng ký consumer — ACK thủ công để lỗi vẫn nằm trong Pending
            // Tin pending (lỗi/chưa ACK) sẽ được RedisStreamRecoveryJob quét và xử lý lại định kỳ
            ticketStreamContainer.receive(
                    Consumer.from(GROUP_NAME, CONSUMER_NAME),
                    StreamOffset.create(STREAM_KEY, ReadOffset.lastConsumed()),
                    ticketEmailConsumer);

            // 4. Khởi động vòng lặp polling
            ticketStreamContainer.start();
            log.info("[TICKET-STREAM] StreamMessageListenerContainer đã được khởi động");
        };
    }

    @Bean(destroyMethod = "stop")
    public StreamMessageListenerContainer<String, MapRecord<String, String, String>> authStreamContainer(
            RedisConnectionFactory factory) {

        StreamMessageListenerContainerOptions<String, MapRecord<String, String, String>> opts = StreamMessageListenerContainerOptions
                .<String, MapRecord<String, String, String>>builder()
                .pollTimeout(Duration.ofSeconds(5))
                .serializer(new StringRedisSerializer())
                .errorHandler(t -> log.warn("[AUTH-STREAM] Kết nối Redis gián đoạn, đang tự động kết nối lại: {}", t.getMessage()))
                .build();

        return StreamMessageListenerContainer.create(factory, opts);
    }

    @Bean
    public ApplicationRunner authStreamInit(
            StringRedisTemplate stringRedisTemplate,
            StreamMessageListenerContainer<String, MapRecord<String, String, String>> authStreamContainer,
            AuthVerifyEmailConsumer authVerifyEmailConsumer) {

        return args -> {

            // 1. Đảm bảo khóa stream tồn tại
            if (!Boolean.TRUE.equals(stringRedisTemplate.hasKey(AUTH_STREAM_KEY))) {
                Map<String, String> body = new HashMap<>();
                body.put("_init", "1");
                stringRedisTemplate.opsForStream()
                        .add(AUTH_STREAM_KEY, body);
                log.info("[AUTH-STREAM] Đã tạo stream '{}'", AUTH_STREAM_KEY);
            }

            // 2. Tạo consumer group
            try {
                stringRedisTemplate.opsForStream()
                        .createGroup(AUTH_STREAM_KEY, ReadOffset.from("0-0"), AUTH_GROUP_NAME);
                log.info("[AUTH-STREAM] Đã tạo consumer group '{}'", AUTH_GROUP_NAME);
            } catch (Exception e) {
                log.info("[AUTH-STREAM] Consumer group '{}' đã tồn tại — OK", AUTH_GROUP_NAME);
            }

            // 3. Đăng ký consumer (tin pending sẽ được RedisStreamRecoveryJob xử lý lại định kỳ)
            authStreamContainer.receive(
                    Consumer.from(AUTH_GROUP_NAME, AUTH_CONSUMER_NAME),
                    StreamOffset.create(AUTH_STREAM_KEY, ReadOffset.lastConsumed()),
                    authVerifyEmailConsumer);

            // 4. Khởi động
            authStreamContainer.start();
            log.info("[AUTH-STREAM] StreamMessageListenerContainer đã được khởi động");
        };
    }

    @Bean(destroyMethod = "stop")
    public StreamMessageListenerContainer<String, MapRecord<String, String, String>> forgotPasswordStreamContainer(
            RedisConnectionFactory factory) {

        StreamMessageListenerContainerOptions<String, MapRecord<String, String, String>> opts = StreamMessageListenerContainerOptions
                .<String, MapRecord<String, String, String>>builder()
                .pollTimeout(Duration.ofSeconds(5))
                .serializer(new StringRedisSerializer())
                .errorHandler(t -> log.warn("[FORGOT-PASSWORD-STREAM] Kết nối Redis gián đoạn, đang tự động kết nối lại: {}", t.getMessage()))
                .build();

        return StreamMessageListenerContainer.create(factory, opts);
    }

    @Bean
    public ApplicationRunner forgotPasswordStreamInit(
            StringRedisTemplate stringRedisTemplate,
            StreamMessageListenerContainer<String, MapRecord<String, String, String>> forgotPasswordStreamContainer,
            AuthForgotPasswordConsumer authForgotPasswordConsumer) {

        return args -> {

            // 1. Đảm bảo khóa stream tồn tại
            if (!Boolean.TRUE.equals(stringRedisTemplate.hasKey(FORGOT_PASSWORD_STREAM_KEY))) {
                Map<String, String> body = new HashMap<>();
                body.put("_init", "1");
                stringRedisTemplate.opsForStream()
                        .add(FORGOT_PASSWORD_STREAM_KEY, body);
                log.info("[FORGOT-PASSWORD-STREAM] Đã tạo stream '{}'", FORGOT_PASSWORD_STREAM_KEY);
            }

            // 2. Tạo consumer group
            try {
                stringRedisTemplate.opsForStream()
                        .createGroup(FORGOT_PASSWORD_STREAM_KEY, ReadOffset.from("0-0"), FORGOT_PASSWORD_GROUP_NAME);
                log.info("[FORGOT-PASSWORD-STREAM] Đã tạo consumer group '{}'", FORGOT_PASSWORD_GROUP_NAME);
            } catch (Exception e) {
                log.info("[FORGOT-PASSWORD-STREAM] Consumer group '{}' đã tồn tại — OK", FORGOT_PASSWORD_GROUP_NAME);
            }

            // 3. Đăng ký consumer
            forgotPasswordStreamContainer.receive(
                    Consumer.from(FORGOT_PASSWORD_GROUP_NAME, FORGOT_PASSWORD_CONSUMER_NAME),
                    StreamOffset.create(FORGOT_PASSWORD_STREAM_KEY, ReadOffset.lastConsumed()),
                    authForgotPasswordConsumer);

            // 4. Khởi động
            forgotPasswordStreamContainer.start();
            log.info("[FORGOT-PASSWORD-STREAM] StreamMessageListenerContainer đã được khởi động");
        };
    }

    @Bean(destroyMethod = "stop")
    public StreamMessageListenerContainer<String, MapRecord<String, String, String>> eventQdrantStreamContainer(
            RedisConnectionFactory factory) {

        StreamMessageListenerContainerOptions<String, MapRecord<String, String, String>> opts = StreamMessageListenerContainerOptions
                .<String, MapRecord<String, String, String>>builder()
                .pollTimeout(Duration.ofSeconds(5))
                .serializer(new StringRedisSerializer())
                .errorHandler(t -> log.warn("[QDRANT-STREAM] Kết nối Redis gián đoạn, đang tự động kết nối lại: {}", t.getMessage()))
                .build();

        return StreamMessageListenerContainer.create(factory, opts);
    }

    @Bean
    public ApplicationRunner eventQdrantStreamInit(
            StringRedisTemplate stringRedisTemplate,
            StreamMessageListenerContainer<String, MapRecord<String, String, String>> eventQdrantStreamContainer,
            EventQdrantConsumer eventQdrantConsumer) {

        return args -> {
            // 1. Đảm bảo khóa stream tồn tại
            if (!Boolean.TRUE.equals(stringRedisTemplate.hasKey(EVENT_QDRANT_STREAM_KEY))) {
                Map<String, String> body = new HashMap<>();
                body.put("_init", "1");
                stringRedisTemplate.opsForStream().add(EVENT_QDRANT_STREAM_KEY, body);
                log.info("[QDRANT-STREAM] Đã tạo stream '{}'", EVENT_QDRANT_STREAM_KEY);
            }

            // 2. Tạo consumer group
            try {
                stringRedisTemplate.opsForStream()
                        .createGroup(EVENT_QDRANT_STREAM_KEY, ReadOffset.from("0-0"), EVENT_QDRANT_GROUP_NAME);
                log.info("[QDRANT-STREAM] Đã tạo consumer group '{}'", EVENT_QDRANT_GROUP_NAME);
            } catch (Exception e) {
                log.info("[QDRANT-STREAM] Consumer group '{}' đã tồn tại — OK", EVENT_QDRANT_GROUP_NAME);
            }

            // 3. Đăng ký consumer
            eventQdrantStreamContainer.receive(
                    Consumer.from(EVENT_QDRANT_GROUP_NAME, EVENT_QDRANT_CONSUMER_NAME),
                    StreamOffset.create(EVENT_QDRANT_STREAM_KEY, ReadOffset.lastConsumed()),
                    eventQdrantConsumer);

            // 4. Khởi động
            eventQdrantStreamContainer.start();
            log.info("[QDRANT-STREAM] StreamMessageListenerContainer đã được khởi động");
        };
    }

    @Bean(destroyMethod = "stop")
    public StreamMessageListenerContainer<String, MapRecord<String, String, String>> reservationInventoryStreamContainer(
            RedisConnectionFactory factory) {

        StreamMessageListenerContainerOptions<String, MapRecord<String, String, String>> opts = StreamMessageListenerContainerOptions
                .<String, MapRecord<String, String, String>>builder()
                .pollTimeout(Duration.ofSeconds(1))
                .serializer(new StringRedisSerializer())
                .errorHandler(t -> log.warn("[RESERVATION-STREAM] Kết nối Redis gián đoạn, đang tự động kết nối lại: {}", t.getMessage()))
                .build();

        return StreamMessageListenerContainer.create(factory, opts);
    }

    @Bean
    public ApplicationRunner reservationInventoryStreamInit(
            StringRedisTemplate stringRedisTemplate,
            StreamMessageListenerContainer<String, MapRecord<String, String, String>> reservationInventoryStreamContainer,
            ReservationInventoryConsumer reservationInventoryConsumer) {

        return args -> {
            if (!Boolean.TRUE.equals(stringRedisTemplate.hasKey(RESERVATION_INVENTORY_STREAM_KEY))) {
                Map<String, String> body = new HashMap<>();
                body.put("_init", "1");
                stringRedisTemplate.opsForStream().add(RESERVATION_INVENTORY_STREAM_KEY, body);
                log.info("[RESERVATION-STREAM] Đã tạo stream '{}'", RESERVATION_INVENTORY_STREAM_KEY);
            }

            try {
                stringRedisTemplate.opsForStream()
                        .createGroup(RESERVATION_INVENTORY_STREAM_KEY, ReadOffset.from("0-0"), RESERVATION_INVENTORY_GROUP_NAME);
                log.info("[RESERVATION-STREAM] Đã tạo consumer group '{}'", RESERVATION_INVENTORY_GROUP_NAME);
            } catch (Exception e) {
                log.info("[RESERVATION-STREAM] Consumer group '{}' đã tồn tại — OK", RESERVATION_INVENTORY_GROUP_NAME);
            }

            reservationInventoryStreamContainer.receive(
                    Consumer.from(RESERVATION_INVENTORY_GROUP_NAME, RESERVATION_INVENTORY_CONSUMER_NAME),
                    StreamOffset.create(RESERVATION_INVENTORY_STREAM_KEY, ReadOffset.lastConsumed()),
                    reservationInventoryConsumer);

            reservationInventoryStreamContainer.start();
            log.info("[RESERVATION-STREAM] StreamMessageListenerContainer đã được khởi động");
        };
    }
}
