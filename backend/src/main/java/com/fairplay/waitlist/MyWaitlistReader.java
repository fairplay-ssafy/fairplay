package com.fairplay.waitlist;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.reservation.dto.ReservationSlotResponse;
import com.fairplay.waitlist.domain.WaitlistStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 내 활성 대기를 순번·승계 예약·슬롯 값과 함께 읽는다.
 *
 * <p>여러 도메인의 값을 한 번에 읽기만 하므로 도메인마다 Service를 거치지 않고 SQL로 조인한다. 슬롯 컬럼과 변환은 {@code
 * MyReservationReader}와 같은 모양이다.
 */
@Component
class MyWaitlistReader {

  // 상태·순번·승계 예약을 한 문장으로 읽는다. 나눠 읽으면 그 사이에 배정·취소가 끼어 서로 어긋날 수 있다.
  // ahead는 같은 슬롯의 WAITING 중 (created_at, id)가 앞선 수다. WaitlistRepository.countAhead와 식이 같다.
  // 승계 예약은 uk_reservation_waitlist 때문에 대기 1건에 많아야 1건이다.
  private static final String SELECT_ACTIVE_SQL =
      """
      SELECT w.id, w.status, w.created_at,
             r.id AS reservation_id, r.expires_at,
             (SELECT COUNT(*) FROM waitlist a
              WHERE a.slot_id = w.slot_id AND a.status = 'WAITING'
                AND (a.created_at < w.created_at
                     OR (a.created_at = w.created_at AND a.id < w.id))) AS ahead,
             s.id AS slot_id, s.start_at, s.end_at, s.price,
             sp.name AS space_name, f.id AS facility_id, f.name AS facility_name
      FROM waitlist w
      JOIN slot s ON s.id = w.slot_id
      JOIN space sp ON sp.id = s.space_id
      JOIN facility f ON f.id = sp.facility_id
      LEFT JOIN reservation r ON r.waitlist_id = w.id
      WHERE w.user_id = ? AND w.status IN ('WAITING', 'OFFERED')
      """;

  private final JdbcTemplate jdbcTemplate;

  MyWaitlistReader(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  /** 순서는 정해져 있지 않다. */
  List<Row> findActive(Long userId) {
    return jdbcTemplate.query(SELECT_ACTIVE_SQL, (rs, rowNum) -> toRow(rs), userId);
  }

  private static Row toRow(ResultSet rs) throws SQLException {
    return new Row(
        rs.getLong("id"),
        WaitlistStatus.valueOf(rs.getString("status")),
        rs.getObject("created_at", LocalDateTime.class),
        rs.getObject("reservation_id", Long.class),
        seoulTime(rs, "expires_at"),
        rs.getInt("ahead"),
        toSlot(rs));
  }

  private static ReservationSlotResponse toSlot(ResultSet rs) throws SQLException {
    return new ReservationSlotResponse(
        rs.getLong("slot_id"),
        rs.getLong("facility_id"),
        rs.getString("facility_name"),
        rs.getString("space_name"),
        seoulTime(rs, "start_at"),
        seoulTime(rs, "end_at"),
        rs.getInt("price"));
  }

  /**
   * Timestamp로 읽으면 JVM 시간대에 따라 값이 바뀔 수 있어 LocalDateTime으로 읽고 +09:00을 붙인다. 컬럼이 NULL이면 null이다.
   */
  private static OffsetDateTime seoulTime(ResultSet rs, String column) throws SQLException {
    LocalDateTime time = rs.getObject(column, LocalDateTime.class);
    return time == null ? null : time.atZone(ClockConfig.SEOUL).toOffsetDateTime();
  }

  /** createdAt은 WAITING 정렬에만 쓰고 응답에 넣지 않는다. ahead는 OFFERED에서도 계산되지만 쓰지 않는다. */
  record Row(
      Long waitlistId,
      WaitlistStatus status,
      LocalDateTime createdAt,
      Long reservationId,
      OffsetDateTime expiresAt,
      int ahead,
      ReservationSlotResponse slot) {}
}
