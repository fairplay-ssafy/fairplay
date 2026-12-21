package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.event.domain.EventType;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.event.payload.ReservationCancelledPayload;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ReservationEventHandlersTest {

  private final ReservationEventHandler<?> cancelled =
      new RecordingEventHandler<>(
          EventType.ReservationCancelled, ReservationCancelledPayload.class);
  private final ReservationEventHandler<?> expired =
      new RecordingEventHandler<>(EventType.OfferExpired, OfferExpiredPayload.class);

  @Test
  @DisplayName("타입마다 처리기가 1개씩이면 타입에 맞는 처리기를 돌려준다")
  void returnsHandlerByType() {
    ReservationEventHandlers handlers = new ReservationEventHandlers(List.of(expired, cancelled));

    assertThat(handlers.get(EventType.ReservationCancelled)).isSameAs(cancelled);
    assertThat(handlers.get(EventType.OfferExpired)).isSameAs(expired);
  }

  @Test
  @DisplayName("처리기가 없는 타입이 있으면 만들 때 실패한다")
  void failsWhenHandlerIsMissing() {
    assertThatThrownBy(() -> new ReservationEventHandlers(List.of(cancelled)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("no handler for OfferExpired");
  }

  @Test
  @DisplayName("한 타입에 처리기가 2개면 만들 때 실패한다")
  void failsWhenHandlerIsDuplicated() {
    assertThatThrownBy(() -> new ReservationEventHandlers(List.of(cancelled, expired, cancelled)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("more than one handler for ReservationCancelled");
  }
}
