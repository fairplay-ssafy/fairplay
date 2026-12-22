package com.fairplay.facility;

import com.fairplay.global.config.ClockConfig;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 슬롯 목록(GET /api/facilities/{facilityId}/slots)을 슬롯·예약·대기 조인으로 읽는다.
 *
 * <p>{@link FacilityDetailReader}와 같은 이유로 JPA 엔티티 없이 SQL로 읽는다. 여러 도메인의 값을 읽기만 하므로 도메인마다
 * Service를 거치지 않는다 ({@code MyWaitlistReader}와 같다). 공간 목록은 {@link FacilityDetailReader#findSpaces}를 쓴다.
 */
@Component
class FacilitySlotReader {

  private static final String SELECT_FACILITY_ACTIVE_SQL =
      "SELECT EXISTS (SELECT 1 FROM facility WHERE id = :facilityId AND status = 'ACTIVE')";

  /**
   * 공간 하나·날짜 하나의 ACTIVE 슬롯을 시작 시각 순으로, 판정에 쓸 값과 함께 한 문장으로 읽는다. 나눠 읽으면 그 사이에 예약·대기·배정이 끼어
   * 상태와 순번이 서로 어긋날 수 있다.
   *
   * <ul>
   *   <li>past: start_at <= NOW(6). 예약 가능 판정({@code SlotRepository.countOpen}의 start_at > NOW(6))의 반대다
   *   <li>available: remaining > 0
   *   <li>waiting_count: 이 슬롯의 WAITING 대기 수 (adr/33-slot-list-state-and-counts.md)
   *   <li>내 예약·대기: uk_reservation_active·uk_waitlist_active 때문에 슬롯마다 많아야 1건이라 행이 늘지 않는다.
   *       비로그인(:userId NULL)이면 둘 다 NULL
   *   <li>my_ahead: 내 대기가 WAITING일 때만. 같은 슬롯 WAITING 중 (created_at, id)가 앞선 수로, {@code
   *       MyWaitlistReader}·{@code WaitlistRepository.countAhead}와 식이 같다
   *   <li>날짜 범위: start_at이 :date 00:00 이상 다음 날 00:00 미만 (uk_slot_space_start 인덱스를 탄다)
   * </ul>
   */
  private static final String SELECT_SLOTS_SQL =
      """
      SELECT s.id, s.start_at, s.end_at, s.price,
             s.start_at <= NOW(6) AS past,
             s.remaining > 0 AS available,
             (SELECT COUNT(*) FROM waitlist c
              WHERE c.slot_id = s.id AND c.status = 'WAITING') AS waiting_count,
             r.id AS my_reservation_id,
             w.id AS my_waitlist_id,
             CASE WHEN w.status = 'WAITING' THEN
                 (SELECT COUNT(*) FROM waitlist a
                  WHERE a.slot_id = s.id AND a.status = 'WAITING'
                    AND (a.created_at < w.created_at
                         OR (a.created_at = w.created_at AND a.id < w.id)))
             END AS my_ahead
      FROM slot s
      LEFT JOIN reservation r
             ON r.slot_id = s.id AND r.user_id = :userId AND r.status IN ('HELD', 'CONFIRMED')
      LEFT JOIN waitlist w
             ON w.slot_id = s.id AND w.user_id = :userId AND w.status IN ('WAITING', 'OFFERED')
      WHERE s.space_id = :spaceId
        AND s.status = 'ACTIVE'
        AND s.start_at >= CAST(:date AS DATETIME)
        AND s.start_at < CAST(:date AS DATETIME) + INTERVAL 1 DAY
      ORDER BY s.start_at
      """;

  private final NamedParameterJdbcTemplate jdbcTemplate;

  FacilitySlotReader(NamedParameterJdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  /** DB의 오늘(CURDATE()). 날짜 기본값과 범위 검사에 쓴다. */
  LocalDate findDbToday() {
    return jdbcTemplate.queryForObject(
        "SELECT CURDATE()", new MapSqlParameterSource(), LocalDate.class);
  }

  /** ACTIVE 시설이면 true. 없거나 HIDDEN이면 false다. */
  boolean existsActiveFacility(Long facilityId) {
    return Boolean.TRUE.equals(
        jdbcTemplate.queryForObject(
            SELECT_FACILITY_ACTIVE_SQL,
            new MapSqlParameterSource().addValue("facilityId", facilityId, Types.BIGINT),
            Boolean.class));
  }

  /**
   * @param userId null이면 비로그인이고 내 예약·대기는 모두 null이다
   */
  List<Row> findSlots(Long spaceId, LocalDate date, Long userId) {
    MapSqlParameterSource params =
        new MapSqlParameterSource()
            .addValue("spaceId", spaceId, Types.BIGINT)
            .addValue("date", date, Types.DATE)
            .addValue("userId", userId, Types.BIGINT);
    return jdbcTemplate.query(SELECT_SLOTS_SQL, params, (rs, rowNum) -> toRow(rs));
  }

  private static Row toRow(ResultSet rs) throws SQLException {
    return new Row(
        rs.getLong("id"),
        seoulTime(rs, "start_at"),
        seoulTime(rs, "end_at"),
        rs.getInt("price"),
        rs.getBoolean("past"),
        rs.getBoolean("available"),
        rs.getInt("waiting_count"),
        rs.getObject("my_reservation_id", Long.class),
        rs.getObject("my_waitlist_id", Long.class),
        rs.getObject("my_ahead", Integer.class));
  }

  /** Timestamp로 읽으면 JVM 시간대에 따라 값이 바뀔 수 있어 LocalDateTime으로 읽고 +09:00을 붙인다. */
  private static OffsetDateTime seoulTime(ResultSet rs, String column) throws SQLException {
    return rs.getObject(column, LocalDateTime.class).atZone(ClockConfig.SEOUL).toOffsetDateTime();
  }

  /**
   * @param myAhead 내 대기가 WAITING일 때만 값이 있다. 내 대기가 없거나 OFFERED면 null
   */
  record Row(
      Long slotId,
      OffsetDateTime startAt,
      OffsetDateTime endAt,
      int price,
      boolean past,
      boolean available,
      int waitingCount,
      Long myReservationId,
      Long myWaitlistId,
      Integer myAhead) {}
}
