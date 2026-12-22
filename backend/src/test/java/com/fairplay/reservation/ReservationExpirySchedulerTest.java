package com.fairplay.reservation;

import static org.mockito.Mockito.*;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import java.util.List;
import org.junit.jupiter.api.*;

class ReservationExpirySchedulerTest {
  @Test
  @DisplayName("한 예약의 경합과 장애가 뒤 예약 만료를 막지 않는다")
  void continuesAfterFailure() {
    var service = mock(ReservationExpiryService.class);
    when(service.findDueIds()).thenReturn(List.of(1L, 2L, 3L));
    doThrow(new BusinessException(ErrorCode.INVALID_STATE)).when(service).expire(1L);
    doThrow(new IllegalStateException("database unavailable")).when(service).expire(2L);
    new ReservationExpiryScheduler(service).expireDue();
    verify(service).expire(3L);
  }
}
