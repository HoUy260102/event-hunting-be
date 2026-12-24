package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.dto.TicketEmailMessage;
import com.example.event.exception.NonRetryableMessageException;
import com.example.event.service.TicketMailService;
import com.example.event.service.TicketPdfService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Consumes batch messages from the Kafka topic "ticket.email-topic".
 *
 * Flow per message (one reservation):
 * 1. Parse JSON payload -> List<TicketEmailMessage>
 * 2. Check Idempotency via _outboxId in MySQL
 * 3. Generate PDFs for each ticket
 * 4. Send one email with all PDFs attached
 * 5. Mark Idempotency as COMPLETED and ACK offset
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TicketEmailConsumer {

    private final TicketPdfService ticketPdfService;
    private final TicketMailService ticketMailService;
    private final KafkaConsumerSupport consumerSupport;

    private static final String LOG_PREFIX = "[TICKET-CONSUMER]";
    private static final String CONSUMER_GROUP = "TICKET_EMAIL";
    private static final Duration LOCK_TIMEOUT = Duration.ofMinutes(2);
    private static final Duration COMPLETED_TTL = Duration.ofDays(7);

    @RetryableTopic(attempts = "3", backoff = @Backoff(delay = 10_000, multiplier = 3.0), numPartitions = "1", concurrency = "1", replicationFactor = "1", topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE, retryTopicSuffix = "-retry", dltTopicSuffix = "-dlt", exclude = {
            NonRetryableMessageException.class, IllegalArgumentException.class, NullPointerException.class })
    @KafkaListener(topics = KafkaTopicConfig.TICKET_EMAIL_TOPIC, groupId = KafkaTopicConfig.TICKET_EMAIL_GROUP, concurrency = "3")
    public void onMessage(ConsumerRecord<String, String> record, Acknowledgment ack) {
        Map<String, String> payload = consumerSupport.parsePayloadMap(record);
        List<TicketEmailMessage> tickets = TicketEmailMessage.fromBatchMap(payload);
        if (tickets.isEmpty()) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Batch ticket rỗng");
        }

        String reservationId = tickets.get(0).getReservationId();
        String outboxId = consumerSupport.extractOutboxId(record, payload);
        if (!StringUtils.hasText(reservationId)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu reservationId");
        }
        if (!StringUtils.hasText(outboxId)) {
            throw new NonRetryableMessageException(LOG_PREFIX + " Thiếu _outboxId");
        }

        log.info("{} Bắt đầu xử lý batch topic={}, partition={}, offset={}, reservationId={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset(), reservationId);

        consumerSupport.executeWithIdempotency(
                CONSUMER_GROUP,
                outboxId,
                LOCK_TIMEOUT,
                COMPLETED_TTL,
                record,
                ack,
                () -> {
                    log.info("{} Đang xử lý {} vé cho đơn hàng {}",
                            LOG_PREFIX, tickets.size(), reservationId);

                    List<byte[]> pdfList = new ArrayList<>();
                    for (TicketEmailMessage ticket : tickets) {
                        pdfList.add(ticketPdfService.generatePdf(ticket));
                    }

                    ticketMailService.sendAllTickets(tickets, pdfList);
                });
    }

    @DltHandler
    public void handleDlt(
            ConsumerRecord<String, String> record,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String exceptionMessage,
            Acknowledgment ack) {
        log.error("{} [DLT] Lỗi gửi email vé: topic={}, partition={}, offset={}, key={}, error={}, payload={}",
                LOG_PREFIX, record.topic(), record.partition(), record.offset(), record.key(),
                exceptionMessage, record.value());
        if (ack != null) {
            ack.acknowledge();
        }
    }
}
