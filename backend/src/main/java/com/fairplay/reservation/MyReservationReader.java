package com.fairplay.reservation;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.reservation.dto.MyReservationResponse;
import com.fairplay.reservation.dto.ReservationSlotResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 한 사용자의 예약을 슬롯·시설·결제 값과 함께 모두 읽는다.
 *
 * <p>여러 도메인의 값을 한 번에 읽기만 하므로 도메인마다 Service를 거치지 않고 SQL로 조인한다.
 */
@Component
@RequiredArgsConstructor
class MyReservationReader {

  // 두 탭을 한 문장으로 읽는다. NOW(6)은 문장마다 달라서 건수와 목록을 따로 읽으면 경계에서 서로 어긋날 수 있다.
  // 결제는 예약 1건에 여러 건이라 조인하지 않고 서브쿼리로 읽는다. 환불 뒤에 다른 결제 행이 있어도 찾도록
  // 환불 금액은 최신 결제가 아니라 REFUNDED 결제의 합이다.
  private static final String SELECT_SQL =
      """
      SELECT r.id, r.reservation_no, r.type, r.status, r.expires_at, r.close_reason,
             s.id AS slot_id, s.start_at, s.end_at, s.price,
             sp.name AS space_name, f.id AS facility_id, f.name AS facility_name,
             (r.status = 'HELD' OR (r.status = 'CONFIRMED' AND s.end_at > NOW(6))) AS upcoming,
             (SELECT p.status FROM payment p
              WHERE p.reservation_id = r.id ORDER BY p.id DESC LIMIT 1) AS latest_payment_status,
             (SELECT SUM(p.amount) FROM payment p
              WHERE p.reservation_id = r.id AND p.status = 'REFUNDED') AS refund_amount
      FROM reservation r
      JOIN slot s ON s.id = r.slot_id
      JOIN space sp ON sp.id = s.space_id
      JOIN facility f ON f.id = sp.facility_id
      WHERE r.user_id = ?
      """;

  private final JdbcTemplate jdbcTemplate;

  /** 순서는 정해져 있지 않다. */
  List<Row> findAll(Long userId) {
    return jdbcTemplate.query(SELECT_SQL, (rs, rowNum) -> toRow(rs), userId);
  }

  private static Row toRow(ResultSet rs) throws SQLException {
    String latestPaymentStatus = rs.getString("latest_payment_status");
    String closeReason = rs.getString("close_reason");
    Integer refundAmount = rs.getObject("refund_amount", Integer.class);
    ReservationSlotResponse slot =
        new ReservationSlotResponse(
            rs.getLong("slot_id"),
            rs.getLong("facility_id"),
            rs.getString("facility_name"),
            rs.getString("space_name"),
            seoulTime(rs, "start_at"),
            seoulTime(rs, "end_at"),
            rs.getInt("price"));
    MyReservationResponse reservation =
        new MyReservationResponse(
            rs.getLong("id"),
            rs.getString("reservation_no"),
            ReservationType.valueOf(rs.getString("type")),
            ReservationStatus.valueOf(rs.getString("status")),
            seoulTime(rs, "expires_at"),
            slot,
            latestPaymentStatus == null ? null : PaymentStatus.valueOf(latestPaymentStatus),
            closeReason == null ? null : CloseReason.valueOf(closeReason),
            refundAmount != null,
            refundAmount);
    return new Row(rs.getBoolean("upcoming"), reservation);
  }

  /** Timestamp로 읽으면 JVM 시간대에 따라 값이 바뀔 수 있어 LocalDateTime으로 읽고 +09:00을 붙인다. */
  private static OffsetDateTime seoulTime(ResultSet rs, String column) throws SQLException {
    return rs.getObject(column, LocalDateTime.class).atZone(ClockConfig.SEOUL).toOffsetDateTime();
  }

  /** upcoming이 false면 지난 탭이다. 모든 예약이 정확히 한 탭에 들어간다. */
  record Row(boolean upcoming, MyReservationResponse reservation) {}
}
