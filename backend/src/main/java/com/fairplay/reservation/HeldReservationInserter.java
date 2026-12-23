package com.fairplay.reservation;

import java.util.function.Function;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * 예약 1행을 INSERT한다. 선착순 임시 예약(NORMAL, HELD), 승계 임시 예약(SUCCESSION, HELD), 무료 일반 예약(NORMAL,
 * CONFIRMED) 세 가지다.
 *
 * <p>JPA save가 아니라 JdbcTemplate을 쓰는 이유는 두 가지다.
 *
 * <ul>
 *   <li>결제 기한·확정 시각을 INSERT 문 안에서 DB NOW(6)으로 계산한다.
 *   <li>JPA는 UNIQUE 위반이 나면 트랜잭션을 롤백 전용으로 표시해 같은 트랜잭션에서 다시 시도할 수 없다. JDBC는 실패한 INSERT 문만
 *       취소되므로 새 예약 번호로 이어서 시도할 수 있다.
 * </ul>
 */
@Component
public class HeldReservationInserter {

  static final int MAX_ATTEMPTS = 10;

  private static final String RESERVATION_NO_CONSTRAINT = "uk_reservation_no";
  private static final String INSERT_SQL =
      """
      INSERT INTO reservation (reservation_no, user_id, slot_id, type, status, expires_at)
      VALUES (:reservationNo, :userId, :slotId, 'NORMAL', 'HELD',
              TIMESTAMPADD(MINUTE, :holdMinutes, NOW(6)))
      """;

  // 기한과 created_at이 같은 문장의 NOW(6)에서 나와야 알림의 "N분"이 정확히 떨어진다 (NotificationTargetReader)
  private static final String INSERT_SUCCESSION_SQL =
      """
      INSERT INTO reservation (reservation_no, user_id, slot_id, type, waitlist_id, status, expires_at)
      VALUES (:reservationNo, :userId, :slotId, 'SUCCESSION', :waitlistId, 'HELD',
              TIMESTAMPADD(MINUTE, :holdMinutes, NOW(6)))
      """;

  // 무료 일반 예약은 결제 기한 없이 바로 확정한다 (docs/schema.sql reservation.expires_at)
  private static final String INSERT_CONFIRMED_SQL =
      """
      INSERT INTO reservation (reservation_no, user_id, slot_id, type, status, expires_at, confirmed_at)
      VALUES (:reservationNo, :userId, :slotId, 'NORMAL', 'CONFIRMED', NULL, NOW(6))
      """;

  private final NamedParameterJdbcTemplate jdbcTemplate;
  private final ReservationNoGenerator reservationNoGenerator;
  private final int holdMinutes;
  private final int successionHoldMinutes;

  HeldReservationInserter(
      NamedParameterJdbcTemplate jdbcTemplate,
      ReservationNoGenerator reservationNoGenerator,
      @Value("${fairplay.hold.minutes}") int holdMinutes,
      @Value("${fairplay.succession.hold-minutes}") int successionHoldMinutes) {
    this.jdbcTemplate = jdbcTemplate;
    this.reservationNoGenerator = reservationNoGenerator;
    this.holdMinutes = holdMinutes;
    this.successionHoldMinutes = successionHoldMinutes;
  }

  /** 새 예약의 id를 돌려준다. 예약 번호가 겹칠 때만 새 번호로 다시 시도하고, 다른 제약 위반은 그대로 던진다. */
  Long insert(Long userId, Long slotId) {
    return insertWithRetry(
        reservationNo ->
            new MapSqlParameterSource()
                .addValue("reservationNo", reservationNo)
                .addValue("userId", userId)
                .addValue("slotId", slotId)
                .addValue("holdMinutes", holdMinutes),
        INSERT_SQL);
  }

  /**
   * 무료 슬롯의 일반 예약을 결제 없이 바로 CONFIRMED로 만들고 id를 돌려준다. expires_at은 NULL, confirmed_at은 DB NOW(6)이다.
   * 예약 번호 재시도는 {@link #insert}와 같다 (adr/44-reservation-no-retry.md).
   */
  Long insertConfirmed(Long userId, Long slotId) {
    return insertWithRetry(
        reservationNo ->
            new MapSqlParameterSource()
                .addValue("reservationNo", reservationNo)
                .addValue("userId", userId)
                .addValue("slotId", slotId),
        INSERT_CONFIRMED_SQL);
  }

  /**
   * 대기 waitlistId에게 넘기는 승계 임시 예약(SUCCESSION, HELD)을 만들고 id를 돌려준다. 기한은 {@code
   * fairplay.succession.hold-minutes}분이고 DB NOW(6)으로 계산한다. 유료·무료 모두 같은 기한이다.
   *
   * <p>FK 검사가 그 사용자의 users 행, slot 행, waitlist 행에 공유 잠금을 건다. 호출하는 쪽이 세 행을 먼저 잠가 둬야 한다.
   */
  public Long insertSuccession(Long userId, Long slotId, Long waitlistId) {
    return insertWithRetry(
        reservationNo ->
            new MapSqlParameterSource()
                .addValue("reservationNo", reservationNo)
                .addValue("userId", userId)
                .addValue("slotId", slotId)
                .addValue("waitlistId", waitlistId)
                .addValue("holdMinutes", successionHoldMinutes),
        INSERT_SUCCESSION_SQL);
  }

  private Long insertWithRetry(
      Function<String, MapSqlParameterSource> paramsForReservationNo, String sql) {
    for (int attempt = 1; ; attempt++) {
      try {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(
            sql, paramsForReservationNo.apply(reservationNoGenerator.next()), keyHolder);
        return keyHolder.getKeyAs(Number.class).longValue();
      } catch (DuplicateKeyException e) {
        if (!isReservationNoDuplicate(e) || attempt == MAX_ATTEMPTS) {
          throw e;
        }
      }
    }
  }

  // MySQL 메시지: Duplicate entry '…' for key 'reservation.uk_reservation_no'
  private static boolean isReservationNoDuplicate(DuplicateKeyException e) {
    String message = e.getMostSpecificCause().getMessage();
    return message != null && message.contains(RESERVATION_NO_CONSTRAINT);
  }
}
