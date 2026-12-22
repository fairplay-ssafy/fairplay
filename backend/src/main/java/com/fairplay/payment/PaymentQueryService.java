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

  private OffsetDateTime time(ResultSet rs, String column) throws SQLException {
    var value = rs.getObject(column, java.time.LocalDateTime.class);
    return value == null ? null : value.atZone(ClockConfig.SEOUL).toOffsetDateTime();
  }
}
