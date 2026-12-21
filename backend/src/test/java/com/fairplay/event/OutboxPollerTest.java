package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.fairplay.event.domain.EventType;
import com.fairplay.event.domain.OutboxEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.common.errors.InterruptException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.quality.Strictness;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

/** 실제 Kafka로 만들기 어려운 실패 위치와 인터럽트를 확인한다. */
@ExtendWith(MockitoExtension.class)
class OutboxPollerTest {

  private static final String TOPIC = "reservation-events";

  private final ObjectMapper objectMapper =
      JsonMapper.builder().addModule(new JavaTimeModule()).build();

  @Mock OutboxService outboxService;
  @Mock KafkaTemplate<String, String> kafkaTemplate;

  private OutboxPoller outboxPoller;

  @BeforeEach
  void setUp() {
    outboxPoller = new OutboxPoller(outboxService, kafkaTemplate, objectMapper, TOPIC, 100);
    List<OutboxEvent> events = List.of(event(1L), event(2L), event(3L));
    when(outboxService.findPending(100)).thenReturn(events);
  }

  /** 인터럽트 상태가 다음 테스트로 넘어가지 않게 지운다. */
  @AfterEach
  void clearInterrupt() {
    Thread.interrupted();
  }

  @Test
  @DisplayName("중간 1건의 ack가 실패로 오면 그 건만 실패로 기록하고 뒤 이벤트를 보내지 않는다")
  void stopsBatchWhenAckFails() {
    when(kafkaTemplate.send(eq(TOPIC), anyString(), anyString()))
        .thenReturn(acked())
        .thenReturn(
            CompletableFuture.failedFuture(
                new KafkaException("Failed to send", new IllegalStateException("broker down"))));

    outboxPoller.publishPending();

    verifyStoppedAtSecond("IllegalStateException: broker down");
  }

  @Test
  @DisplayName("중간 1건에서 send()가 바로 예외를 던져도 그 건만 실패로 기록하고 뒤 이벤트를 보내지 않는다")
  void stopsBatchWhenSendThrows() {
    when(kafkaTemplate.send(eq(TOPIC), anyString(), anyString()))
        .thenReturn(acked())
        .thenThrow(new KafkaException("Send failed", new IllegalStateException("no metadata")));

    outboxPoller.publishPending();

    verifyStoppedAtSecond("IllegalStateException: no metadata");
  }

  @Test
  @DisplayName("ack를 기다리다 인터럽트되면 실패로 기록하지 않고 인터럽트 상태로 끝낸다")
  void stopsWithoutRecordingWhenInterruptedWhileWaiting() {
    when(kafkaTemplate.send(eq(TOPIC), anyString(), anyString()))
        .thenAnswer(
            invocation -> {
              Thread.currentThread().interrupt();
              return new CompletableFuture<>();
            });

    outboxPoller.publishPending();

    verifyInterruptedAtFirst();
  }

  @Test
  @DisplayName("send() 안에서 인터럽트되면 실패로 기록하지 않고 인터럽트 상태로 끝낸다")
  void stopsWithoutRecordingWhenInterruptedInsideSend() {
    // InterruptException은 실제 KafkaProducer처럼 생성될 때 인터럽트 상태를 되살린다
    when(kafkaTemplate.send(eq(TOPIC), anyString(), anyString()))
        .thenAnswer(
            invocation -> {
              throw new InterruptException(new InterruptedException());
            });

    outboxPoller.publishPending();

    verifyInterruptedAtFirst();
  }

  private void verifyStoppedAtSecond(String error) {
    verify(kafkaTemplate, times(2)).send(eq(TOPIC), anyString(), anyString());
    verify(outboxService).markPublished(1L);
    verify(outboxService).markFailed(2L, error);
    verify(outboxService, times(1)).markPublished(anyLong());
    verify(outboxService, times(1)).markFailed(anyLong(), any());
  }

  private void verifyInterruptedAtFirst() {
    assertThat(Thread.currentThread().isInterrupted()).isTrue();
    verify(kafkaTemplate, times(1)).send(eq(TOPIC), anyString(), anyString());
    verify(outboxService, never()).markPublished(anyLong());
    verify(outboxService, never()).markFailed(anyLong(), any());
  }

  private static CompletableFuture<SendResult<String, String>> acked() {
    return CompletableFuture.completedFuture(null);
  }

  /** id와 occurredAt은 DB가 채우는 값이라 mock으로 준다. */
  private static OutboxEvent event(Long id) {
    OutboxEvent event = mock(OutboxEvent.class, withSettings().strictness(Strictness.LENIENT));
    when(event.getId()).thenReturn(id);
    when(event.getEventId()).thenReturn(UUID.randomUUID());
    when(event.getEventType()).thenReturn(EventType.ReservationCancelled);
    when(event.getSlotId()).thenReturn(508L);
    when(event.getOccurredAt()).thenReturn(LocalDateTime.of(2026, 12, 5, 18, 16, 30));
    when(event.getPayload()).thenReturn("{\"reservationId\": 9001}");
    return event;
  }
}
