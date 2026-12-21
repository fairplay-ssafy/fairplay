package com.fairplay.reservation;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 화면 표시용 예약 번호 FP-MMDD-NNNN. MMDD는 예약을 만든 날(서울), NNNN은 난수다.
 *
 * <p>겹칠 수 있다. 중복은 uk_reservation_no가 막고 {@link HeldReservationInserter}가 새 번호로 다시 시도한다.
 */
@Component
@RequiredArgsConstructor
class ReservationNoGenerator {

  private static final DateTimeFormatter MONTH_DAY = DateTimeFormatter.ofPattern("MMdd");

  private final Clock clock;

  String next() {
    String monthDay = LocalDate.now(clock).format(MONTH_DAY);
    return String.format("FP-%s-%04d", monthDay, ThreadLocalRandom.current().nextInt(10_000));
  }
}
