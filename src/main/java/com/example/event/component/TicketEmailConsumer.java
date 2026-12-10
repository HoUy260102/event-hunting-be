package com.example.event.component;

import com.example.event.config.RedisStreamConfig;
import com.example.event.constant.IdempotencyExecutionResult;
import com.example.event.dto.TicketEmailMessage;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.TicketMailService;
import com.example.event.service.TicketPdfService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.stream.StreamListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Consumes batch messages from the Redis Stream "stream:ticket-email".
 *
 * Flow per message (one reservation):
 * 1. Parse fields -> List<TicketEmailMessage>
 * 2. Check Idempotency via _outboxId in MySQL
 * 3. Generate PDFs for each ticket
 * 4. Send one email with all PDFs attached
 * 5. Mark Idempotency as COMPLETED and ACK
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TicketEmailConsumer
        implements StreamListener<String, MapRecord<String, String, String>> {

    private final TicketPdfService ticketPdfService;
    private final TicketMailService ticketMailService;
    private final StringRedisTemplate stringRedisTemplate;
    private final ConsumerIdempotencyService consumerIdempotencyService;

    private static final String CONSUMER_GROUP = "TICKET_EMAIL";
    private static final Duration LOCK_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration COMPLETED_TTL = Duration.ofDays(7);

    @Override
    public void onMessage(MapRecord<String, String, String> record) {
        String recordId = record.getId().getValue();
        log.info("[TICKET-CONSUMER] Bắt đầu xử lý batch record={}", recordId);

        try {
            // 1. Parse batch tickets from Map
            List<TicketEmailMessage> tickets = TicketEmailMessage.fromBatchMap(record.getValue());
            if (tickets.isEmpty()) {
                log.warn("[TICKET-CONSUMER] Batch record {} rỗng, tiến hành ACK.", recordId);
                ack(record);
                return;
            }

            String reservationId = tickets.get(0).getReservationId();
            String outboxId = record.getValue().get("_outboxId");
            if (reservationId == null || reservationId.isBlank() || outboxId == null || outboxId.isBlank()) {
                log.error(
                        "[TICKET-CONSUMER] Thiếu reservationId hoặc _outboxId trong record={}, tiến hành ACK để bỏ qua.",
                        recordId);
                ack(record);
                return;
            }

            // 2. Kiểm tra Idempotency trên MySQL và gửi mail ngoài DB transaction
            IdempotencyExecutionResult result = consumerIdempotencyService.executeIdempotently(
                    CONSUMER_GROUP,
                    outboxId,
                    LOCK_TIMEOUT,
                    COMPLETED_TTL,
                    () -> {
                        log.info("[TICKET-CONSUMER] Đang xử lý {} vé cho đơn hàng {}",
                                tickets.size(), reservationId);

                        List<byte[]> pdfList = new ArrayList<>();
                        for (TicketEmailMessage ticket : tickets) {
                            pdfList.add(ticketPdfService.generatePdf(ticket));
                        }

                        ticketMailService.sendAllTickets(tickets, pdfList);
                    });

            switch (result) {
                case EXECUTED -> {
                    ack(record);
                    log.info("[TICKET-CONSUMER] Xử lý thành công record={}, outboxId={} cho đơn hàng {}",
                            recordId, outboxId, reservationId);
                }
                case ALREADY_COMPLETED -> {
                    log.info(
                            "[TICKET-CONSUMER] Email cho reservationId={} (outboxId={}) đã được gửi thành công trước đó. Bỏ qua và ACK record={}",
                            reservationId, outboxId, recordId);
                    ack(record);
                }
                case IN_PROGRESS -> log.warn(
                        "[TICKET-CONSUMER] Đơn hàng reservationId={} (outboxId={}) đang được worker khác xử lý. Bỏ qua record={}",
                        reservationId, outboxId, recordId);
            }

        } catch (Exception e) {
            log.error("[TICKET-CONSUMER] Xử lý thất bại batch record={}: {}",
                    recordId, e.getMessage(), e);
        }
    }

    private void ack(MapRecord<String, String, String> record) {
        stringRedisTemplate.opsForStream().acknowledge(
                RedisStreamConfig.STREAM_KEY,
                RedisStreamConfig.GROUP_NAME,
                record.getId());
    }
}
