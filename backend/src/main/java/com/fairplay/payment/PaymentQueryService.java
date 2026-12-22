package com.fairplay.payment;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.error.*;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.payment.dto.PaymentDetailResponse;
import com.fairplay.reservation.domain.ReservationStatus;
import java.sql.*;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaymentQueryService {
  private final JdbcTemplate jdbc;

  @Transactional(readOnly = true)
  public PaymentDetailResponse get(Long userId, Long paymentId) {
    var rows =
        jdbc.query(
            "SELECT p.*, r.user_id, r.status AS reservation_status FROM payment p JOIN reservation r ON r.id=p.reservation_id WHERE p.id=?",
            (rs, n) -> {
              if (rs.getLong("user_id") != userId) throw new BusinessException(ErrorCode.FORBIDDEN);
              return new PaymentDetailResponse(
                  rs.getLong("id"),
                  rs.getLong("reservation_id"),
                  rs.getString("scenario"),
                  PaymentStatus.valueOf(rs.getString("status")),
                  rs.getInt("amount"),
                  time(rs, "created_at"),
                  time(rs, "responded_at"),
                  time(rs, "refunded_at"),
                  rs.getString("refund_reason"),
                  ReservationStatus.valueOf(rs.getString("reservation_status")));
            },
            paymentId);
    if (rows.isEmpty()) throw new BusinessException(ErrorCode.NOT_FOUND);
    return rows.getFirst();
  }

  /**
   * 이 예약에 결과를 기다리는 결제(PENDING)가 있는지 본다. 포기(#45)가 users·slot 행을 잠근 뒤 같은 트랜잭션에서 부른다.
   *
   * <p>잠그지 않고 읽는다. 결제 생성·PENDING 전이(PaymentService)와 지연 결과 처리(DelayedPaymentService)가 모두 같은 users
   * 행을 먼저 FOR UPDATE로 잡으므로, 호출 쪽이 그 행을 잡은 뒤의 일반 읽기는 최신 커밋 값과 같다. pending_flag로 잠금 읽기를 하면 행이
   * 없을 때 uk_payment_one_pending에 간격 잠금이 걸려 다른 예약의 결제가 기다린다(PaymentRefunder 주석의 #58 실측).
   */
  @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
  public boolean hasPending(Long reservationId) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM payment WHERE reservation_id = ? AND status = 'PENDING'",
            Integer.class,
            reservationId);
    return count != null && count > 0;
  }

  private OffsetDateTime time(ResultSet rs, String column) throws SQLException {
    var value = rs.getObject(column, java.time.LocalDateTime.class);
    return value == null ? null : value.atZone(ClockConfig.SEOUL).toOffsetDateTime();
  }
}
