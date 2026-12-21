package com.fairplay.reservation;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.reservation.dto.MyReservationDetailResponse;
import com.fairplay.reservation.dto.MyReservationDetailResponse.LatestPayment;
import com.fairplay.reservation.dto.MyReservationDetailResponse.WaitlistInfo;
import com.fairplay.reservation.dto.MyReservationResponse;
import com.fairplay.reservation.dto.ReservationSlotResponse;
import com.fairplay.waitlist.domain.WaitlistStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 내 예약을 슬롯·시설·결제·대기 값과 함께 읽는다.
 *
 * <p>여러 도메인의 값을 한 번에 읽기만 하므로 도메인마다 Service를 거치지 않고 SQL로 조인한다.
 */
@Component
class MyReservationReader {

  /** {@link #toSlot}이 읽는 컬럼. */
  private static final String SLOT_COLUMNS =
      """
      s.id AS slot_id, s.start_at, s.end_at, s.price,
      sp.name AS space_name, f.id AS facility_id, f.name AS facility_name
      """;

  private static final String SLOT_JOINS =
      """
      JOIN slot s ON s.id = r.slot_id
      JOIN space sp ON sp.id = s.space_id
      JOIN facility f ON f.id = sp.facility_id
      """;

  // 두 탭을 한 문장으로 읽는다. NOW(6)은 문장마다 달라서 건수와 목록을 따로 읽으면 경계에서 서로 어긋날 수 있다.
  // 결제는 예약 1건에 여러 건이라 조인하지 않고 서브쿼리로 읽는다. 환불 뒤에 다른 결제 행이 있어도 찾도록
  // 환불 금액은 최신 결제가 아니라 REFUNDED 결제의 합이다.
  private static final String SELECT_SQL =
      """
      SELECT r.id, r.reservation_no, r.type, r.status, r.expires_at, r.close_reason,
             (r.status = 'HELD' OR (r.status = 'CONFIRMED' AND s.end_at > NOW(6))) AS upcoming,
             (SELECT p.status FROM payment p
              WHERE p.reservation_id = r.id ORDER BY p.id DESC LIMIT 1) AS latest_payment_status,
             (SELECT SUM(p.amount) FROM payment p
              WHERE p.reservation_id = r.id AND p.status = 'REFUNDED') AS refund_amount,
      """
          + SLOT_COLUMNS
          + "FROM reservation r\n"
          + SLOT_JOINS
          + "WHERE r.user_id = ?\n";

  private static final String SELECT_HELD_SQL = SELECT_SQL + "AND r.status = 'HELD'\n";

  // 예약·결제·대기를 한 문장으로 읽는다. 나눠 읽으면 그 사이에 결제가 승인되어 예약은 HELD, 결제는 APPROVED로 섞일 수 있다.
  private static final String SELECT_DETAIL_SQL =
      """
      SELECT r.id, r.user_id, r.reservation_no, r.type, r.status,
             r.expires_at, r.confirmed_at, r.closed_at, r.close_reason,
             u.name AS holder_name,
             s.start_at - INTERVAL ? MINUTE AS cancel_deadline,
             (r.status = 'CONFIRMED'
              AND NOW(6) < s.start_at - INTERVAL ? MINUTE) AS cancellable,
             p.id AS payment_id, p.status AS payment_status, p.amount AS payment_amount,
             w.id AS waitlist_id, w.status AS waitlist_status,
      """
          + SLOT_COLUMNS
          + "FROM reservation r\n"
          + SLOT_JOINS
          + """
          JOIN users u ON u.id = r.user_id
          LEFT JOIN waitlist w ON w.id = r.waitlist_id
          LEFT JOIN payment p ON p.id =
            (SELECT MAX(lp.id) FROM payment lp WHERE lp.reservation_id = r.id)
          WHERE r.id = ?
          """;

  private final JdbcTemplate jdbcTemplate;
  private final int cancelDeadlineMinutes;

  MyReservationReader(
      JdbcTemplate jdbcTemplate,
      @Value("${fairplay.cancel.deadline-minutes}") int cancelDeadlineMinutes) {
    this.jdbcTemplate = jdbcTemplate;
    this.cancelDeadlineMinutes = cancelDeadlineMinutes;
  }

  /** 순서는 정해져 있지 않다. */
  List<Row> findAll(Long userId) {
    return jdbcTemplate.query(SELECT_SQL, (rs, rowNum) -> toRow(rs), userId);
  }

  /** 결제를 기다리는 예약. 기한이 지났어도 만료 처리 전이면 포함한다. 순서는 정해져 있지 않다. */
  List<MyReservationResponse> findHeld(Long userId) {
    return jdbcTemplate.query(SELECT_HELD_SQL, (rs, rowNum) -> toRow(rs).reservation(), userId);
  }

  /** 소유자를 가리지 않고 읽는다. 없는 예약(404)과 남의 예약(403)을 구분해야 해서 소유자는 호출한 쪽이 비교한다. */
  Optional<DetailRow> findDetail(Long reservationId) {
    return DataAccessUtils.optionalResult(
        jdbcTemplate.query(
            SELECT_DETAIL_SQL,
            (rs, rowNum) -> toDetailRow(rs),
            cancelDeadlineMinutes,
            cancelDeadlineMinutes,
            reservationId));
  }

  private static Row toRow(ResultSet rs) throws SQLException {
    String latestPaymentStatus = rs.getString("latest_payment_status");
    Integer refundAmount = rs.getObject("refund_amount", Integer.class);
    MyReservationResponse reservation =
        new MyReservationResponse(
            rs.getLong("id"),
            rs.getString("reservation_no"),
            ReservationType.valueOf(rs.getString("type")),
            ReservationStatus.valueOf(rs.getString("status")),
            seoulTime(rs, "expires_at"),
            toSlot(rs),
            latestPaymentStatus == null ? null : PaymentStatus.valueOf(latestPaymentStatus),
            closeReason(rs),
            refundAmount != null,
            refundAmount);
    return new Row(rs.getBoolean("upcoming"), reservation);
  }

  private static DetailRow toDetailRow(ResultSet rs) throws SQLException {
    MyReservationDetailResponse reservation =
        new MyReservationDetailResponse(
            rs.getLong("id"),
            rs.getString("reservation_no"),
            ReservationType.valueOf(rs.getString("type")),
            ReservationStatus.valueOf(rs.getString("status")),
            rs.getString("holder_name"),
            toSlot(rs),
            seoulTime(rs, "expires_at"),
            seoulTime(rs, "confirmed_at"),
            seoulTime(rs, "cancel_deadline"),
            rs.getBoolean("cancellable"),
            seoulTime(rs, "closed_at"),
            closeReason(rs),
            latestPayment(rs),
            waitlist(rs));
    return new DetailRow(rs.getLong("user_id"), reservation);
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

  private static CloseReason closeReason(ResultSet rs) throws SQLException {
    String closeReason = rs.getString("close_reason");
    return closeReason == null ? null : CloseReason.valueOf(closeReason);
  }

  private static LatestPayment latestPayment(ResultSet rs) throws SQLException {
    Long paymentId = rs.getObject("payment_id", Long.class);
    return paymentId == null
        ? null
        : new LatestPayment(
            paymentId,
            PaymentStatus.valueOf(rs.getString("payment_status")),
            rs.getInt("payment_amount"));
  }

  private static WaitlistInfo waitlist(ResultSet rs) throws SQLException {
    Long waitlistId = rs.getObject("waitlist_id", Long.class);
    return waitlistId == null
        ? null
        : new WaitlistInfo(waitlistId, WaitlistStatus.valueOf(rs.getString("waitlist_status")));
  }

  /**
   * Timestamp로 읽으면 JVM 시간대에 따라 값이 바뀔 수 있어 LocalDateTime으로 읽고 +09:00을 붙인다. 컬럼이 NULL이면 null이다.
   */
  private static OffsetDateTime seoulTime(ResultSet rs, String column) throws SQLException {
    LocalDateTime time = rs.getObject(column, LocalDateTime.class);
    return time == null ? null : time.atZone(ClockConfig.SEOUL).toOffsetDateTime();
  }

  /** upcoming이 false면 지난 탭이다. 모든 예약이 정확히 한 탭에 들어간다. */
  record Row(boolean upcoming, MyReservationResponse reservation) {}

  record DetailRow(Long ownerId, MyReservationDetailResponse reservation) {}
}
