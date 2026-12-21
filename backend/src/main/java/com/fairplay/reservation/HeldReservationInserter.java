package com.fairplay.reservation;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * 선착순 임시 예약(NORMAL, HELD) 1행을 INSERT한다.
 *
 * <p>JPA save가 아니라 JdbcTemplate을 쓰는 이유는 두 가지다.
 *
 * <ul>
 *   <li>결제 기한을 INSERT 문 안에서 DB NOW(6)으로 계산한다.
 *   <li>JPA는 UNIQUE 위반이 나면 트랜잭션을 롤백 전용으로 표시해 같은 트랜잭션에서 다시 시도할 수 없다. JDBC는 실패한 INSERT 문만
 *       취소되므로 새 예약 번호로 이어서 시도할 수 있다.
 * </ul>
 */
@Component
class HeldReservationInserter {

  static final int MAX_ATTEMPTS = 10;

  private static final String RESERVATION_NO_CONSTRAINT = "uk_reservation_no";
  private static final String INSERT_SQL =
      """
      INSERT INTO reservation (reservation_no, user_id, slot_id, type, status, expires_at)
      VALUES (:reservationNo, :userId, :slotId, 'NORMAL', 'HELD',
              TIMESTAMPADD(MINUTE, :holdMinutes, NOW(6)))
      """;

  private final NamedParameterJdbcTemplate jdbcTemplate;
  private final ReservationNoGenerator reservationNoGenerator;
  private final int holdMinutes;

  HeldReservationInserter(
      NamedParameterJdbcTemplate jdbcTemplate,
      ReservationNoGenerator reservationNoGenerator,
      @Value("${fairplay.hold.minutes}") int holdMinutes) {
    this.jdbcTemplate = jdbcTemplate;
    this.reservationNoGenerator = reservationNoGenerator;
    this.holdMinutes = holdMinutes;
  }

  /** 새 예약의 id를 돌려준다. 예약 번호가 겹칠 때만 새 번호로 다시 시도하고, 다른 제약 위반은 그대로 던진다. */
  Long insert(Long userId, Long slotId) {
    for (int attempt = 1; ; attempt++) {
      try {
        return insertOnce(reservationNoGenerator.next(), userId, slotId);
      } catch (DuplicateKeyException e) {
        if (!isReservationNoDuplicate(e) || attempt == MAX_ATTEMPTS) {
          throw e;
        }
      }
    }
  }

  private Long insertOnce(String reservationNo, Long userId, Long slotId) {
    MapSqlParameterSource params =
        new MapSqlParameterSource()
            .addValue("reservationNo", reservationNo)
            .addValue("userId", userId)
            .addValue("slotId", slotId)
            .addValue("holdMinutes", holdMinutes);
    KeyHolder keyHolder = new GeneratedKeyHolder();
    jdbcTemplate.update(INSERT_SQL, params, keyHolder);
    return keyHolder.getKeyAs(Number.class).longValue();
  }

  // MySQL 메시지: Duplicate entry '…' for key 'reservation.uk_reservation_no'
  private static boolean isReservationNoDuplicate(DuplicateKeyException e) {
    String message = e.getMostSpecificCause().getMessage();
    return message != null && message.contains(RESERVATION_NO_CONSTRAINT);
  }
}
