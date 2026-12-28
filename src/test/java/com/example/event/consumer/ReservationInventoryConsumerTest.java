package com.example.event.consumer;

import com.example.event.config.KafkaTopicConfig;
import com.example.event.constant.ReservationStatus;
import com.example.event.entity.*;
import com.example.event.repository.ReservationRepository;
import com.example.event.repository.SeatRepository;
import com.example.event.repository.TicketTierRepository;
import com.example.event.repository.TicketTypeRepository;
import com.example.event.service.ConsumerIdempotencyService;
import com.example.event.service.DistributedLockService;
import com.example.event.service.LockService;
import com.example.event.service.ReservationTimeoutScheduleService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReservationInventoryConsumerTest {

        @Mock
        private ConsumerIdempotencyService consumerIdempotencyService;

        @Mock
        private DistributedLockService distributedLockService;

        @Mock
        private TransactionTemplate transactionTemplate;

        @Mock
        private ReservationRepository reservationRepository;

        @Mock
        private TicketTypeRepository ticketTypeRepository;

        @Mock
        private TicketTierRepository ticketTierRepository;

        @Mock
        private SeatRepository seatRepository;

        @Mock
        private LockService lockService;

        @Mock
        private SimpMessagingTemplate messagingTemplate;

        @Mock
        private ReservationTimeoutScheduleService reservationTimeoutScheduleService;

        @Mock
        private Acknowledgment acknowledgment;

        private ReservationInventoryConsumer consumer;

        @BeforeEach
        void setUp() {
                ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
                KafkaConsumerSupport consumerSupport = new KafkaConsumerSupport(objectMapper,
                                consumerIdempotencyService);
                consumer = new ReservationInventoryConsumer(
                                consumerSupport,
                                consumerIdempotencyService,
                                distributedLockService,
                                transactionTemplate,
                                reservationRepository,
                                ticketTypeRepository,
                                ticketTierRepository,
                                seatRepository,
                                lockService,
                                messagingTemplate,
                                reservationTimeoutScheduleService);

                lenient().doAnswer(inv -> {
                        ((Runnable) inv.getArgument(4)).run();
                        return null;
                }).when(distributedLockService).executeWithLock(
                                anyString(), anyLong(), anyLong(), any(), any(Runnable.class));

                lenient().when(transactionTemplate.execute(any())).thenAnswer(inv -> {
                        TransactionCallback<?> callback = inv.getArgument(0);
                        return callback.doInTransaction(mock(TransactionStatus.class));
                });
        }

        @Test
        @DisplayName("Should mark completed in transaction, reserve inventory, notify WebSocket outside tx, and ACK")
        void onMessage_Success_ReservesAndNotifiesOutsideTx() {
                Reservation reservation = buildWaitingReservation(true);
                when(consumerIdempotencyService.tryMarkCompletedInTransaction(
                                eq("RESERVATION_INVENTORY"), eq("outbox-1"), eq(Duration.ofDays(7))))
                                .thenReturn(true);
                when(reservationRepository.findReservationByIdForUpdate("res-1")).thenReturn(reservation);
                when(ticketTypeRepository.incrementReservedQuantity(eq("type-1"), eq(1), any(),
                                eq("inventory-consumer")))
                                .thenReturn(1);
                when(ticketTierRepository.incrementReservedQuantity(eq("tier-1"), eq(1), any(),
                                eq("inventory-consumer")))
                                .thenReturn(1);
                when(seatRepository.holdSeats(eq(List.of("seat-1")), eq("user-1"), any(), any()))
                                .thenReturn(1);

                ConsumerRecord<String, String> record = new ConsumerRecord<>(
                                KafkaTopicConfig.RESERVATION_INVENTORY_TOPIC,
                                0,
                                1L,
                                "res-1",
                                "{\"reservationId\":\"res-1\",\"_outboxId\":\"outbox-1\"}");

                consumer.onMessage(record, acknowledgment);

                assertEquals(ReservationStatus.PENDING, reservation.getStatus());

                InOrder order = inOrder(
                                consumerIdempotencyService,
                                reservationRepository,
                                messagingTemplate,
                                acknowledgment);
                order.verify(consumerIdempotencyService).tryMarkCompletedInTransaction(
                                "RESERVATION_INVENTORY", "outbox-1", Duration.ofDays(7));
                order.verify(reservationRepository).save(reservation);
                order.verify(messagingTemplate).convertAndSend(eq("/topic/show/show-1/seats"), any(Object.class));
                order.verify(messagingTemplate).convertAndSend(eq("/topic/reservations/res-1/status"),
                                any(Object.class));
                order.verify(acknowledgment).acknowledge();
                verifyNoInteractions(lockService);
        }

        @Test
        @DisplayName("Should skip inventory update and WebSocket when idempotency key already exists, and ACK")
        void onMessage_Duplicate_SkipsAndAcks() {
                when(consumerIdempotencyService.tryMarkCompletedInTransaction(
                                eq("RESERVATION_INVENTORY"), eq("outbox-dup"), eq(Duration.ofDays(7))))
                                .thenReturn(false);

                ConsumerRecord<String, String> record = new ConsumerRecord<>(
                                KafkaTopicConfig.RESERVATION_INVENTORY_TOPIC,
                                0,
                                2L,
                                "res-1",
                                "{\"reservationId\":\"res-1\",\"_outboxId\":\"outbox-dup\"}");

                consumer.onMessage(record, acknowledgment);

                verifyNoInteractions(reservationRepository, ticketTypeRepository, ticketTierRepository, seatRepository,
                                lockService, messagingTemplate);
                verify(acknowledgment).acknowledge();
        }

        @Test
        @DisplayName("Should reject in second transaction with idempotency + Redis unlock, then notify WebSocket and ACK")
        void onMessage_TierSoldOut_RejectsInSecondTxAndReleasesRedis() {
                Reservation reservation = buildWaitingReservation(true);
                when(consumerIdempotencyService.tryMarkCompletedInTransaction(
                                eq("RESERVATION_INVENTORY"), eq("outbox-soldout"), eq(Duration.ofDays(7))))
                                .thenReturn(true, true);
                when(reservationRepository.findReservationByIdForUpdate("res-1")).thenReturn(reservation);
                when(ticketTypeRepository.incrementReservedQuantity(eq("type-1"), eq(1), any(),
                                eq("inventory-consumer")))
                                .thenReturn(1);
                when(ticketTierRepository.incrementReservedQuantity(eq("tier-1"), eq(1), any(),
                                eq("inventory-consumer")))
                                .thenReturn(0);

                ConsumerRecord<String, String> record = new ConsumerRecord<>(
                                KafkaTopicConfig.RESERVATION_INVENTORY_TOPIC,
                                0,
                                3L,
                                "res-1",
                                "{\"reservationId\":\"res-1\",\"_outboxId\":\"outbox-soldout\"}");

                consumer.onMessage(record, acknowledgment);

                assertEquals(ReservationStatus.FAILED, reservation.getStatus());

                InOrder order = inOrder(
                                reservationRepository,
                                lockService,
                                reservationTimeoutScheduleService,
                                messagingTemplate,
                                acknowledgment);
                order.verify(reservationRepository).save(reservation);
                order.verify(lockService).unlockSeatsReservationItem(eq("show-1"), anyList(), eq("lock-1"));
                order.verify(reservationTimeoutScheduleService).remove("res-1");
                order.verify(messagingTemplate).convertAndSend(eq("/topic/reservations/res-1/status"),
                                any(Object.class));
                order.verify(acknowledgment).acknowledge();
                verify(transactionTemplate, times(2)).execute(any());
        }

        @Test
        @DisplayName("Should not ACK when technical DB error occurs")
        void onMessage_TechnicalError_DoesNotAck() {
                when(consumerIdempotencyService.tryMarkCompletedInTransaction(
                                eq("RESERVATION_INVENTORY"), eq("outbox-err"), eq(Duration.ofDays(7))))
                                .thenThrow(new RuntimeException("DB connection lost"));

                ConsumerRecord<String, String> record = new ConsumerRecord<>(
                                KafkaTopicConfig.RESERVATION_INVENTORY_TOPIC,
                                0,
                                4L,
                                "res-1",
                                "{\"reservationId\":\"res-1\",\"_outboxId\":\"outbox-err\"}");

                assertThrows(RuntimeException.class, () -> consumer.onMessage(record, acknowledgment));

                verify(acknowledgment, never()).acknowledge();
                verifyNoInteractions(messagingTemplate);
        }

        private Reservation buildWaitingReservation(boolean withSeat) {
                User user = new User();
                user.setId("user-1");

                Show show = new Show();
                show.setId("show-1");

                TicketType ticketType = new TicketType();
                ticketType.setId("type-1");

                TicketTier ticketTier = new TicketTier();
                ticketTier.setId("tier-1");

                Reservation reservation = new Reservation();
                reservation.setId("res-1");
                reservation.setCode("RES001");
                reservation.setLockToken("lock-1");
                reservation.setStatus(ReservationStatus.WAITING_INVENTORY);
                reservation.setExpiresAt(LocalDateTime.now().plusMinutes(10));
                reservation.setUser(user);
                reservation.setShow(show);

                ReservationItem item = new ReservationItem();
                item.setId("item-1");
                item.setReservation(reservation);
                item.setTicketType(ticketType);
                item.setTicketTier(ticketTier);
                item.setQuantity(1);
                if (withSeat) {
                        Seat seat = new Seat();
                        seat.setId("seat-1");
                        item.setSeat(seat);
                        item.setSeatCode("A1");
                }
                reservation.setItems(List.of(item));
                return reservation;
        }
}
