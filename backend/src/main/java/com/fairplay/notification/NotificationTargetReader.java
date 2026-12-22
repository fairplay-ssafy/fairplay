package com.fairplay.notification;

import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 예약 id로 알림 받는 사람과 문구에 넣을 값을 읽는다.
 *
 * <p>네 테이블의 값을 한 번에 읽기만 하므로 도메인마다 Service를 거치지 않고 SQL로 조인한다.
 */
@Component
@RequiredArgsConstructor
class NotificationTargetReader {

  // 결제 시간은 설정값이 아니라 저장된 예약에서 구한다. created_at과 expires_at이 같은 INSERT 문의 NOW(6)에서
  // 나와야 정확히 떨어진다 (TIMESTAMPDIFF는 분 미만을 버린다).
  private static final String SELECT_SQL =
      """
      SELECT r.user_id, f.name AS facility_name, s.start_at, s.price,
             TIMESTAMPDIFF(MINUTE, r.created_at, r.expires_at) AS hold_minutes
      FROM reservation r
      JOIN slot s ON s.id = r.slot_id
      JOIN space sp ON sp.id = s.space_id
      JOIN facility f ON f.id = sp.facility_id
      WHERE r.id = ?
      """;

  private final JdbcTemplate jdbcTemplate;

  NotificationTarget get(Long reservationId) {
    List<NotificationTarget> targets =
        jdbcTemplate.query(
            SELECT_SQL,
            (rs, rowNum) ->
                new NotificationTarget(
                    rs.getLong("user_id"),
                    rs.getString("facility_name"),
                    // Timestamp로 읽으면 JVM 시간대에 따라 값이 바뀔 수 있다
                    rs.getObject("start_at", LocalDateTime.class),
                    rs.getLong("hold_minutes"),
                    rs.getInt("price")),
            reservationId);
    if (targets.isEmpty()) {
      throw new IllegalArgumentException("reservation not found: " + reservationId);
    }
    return targets.get(0);
  }
}
