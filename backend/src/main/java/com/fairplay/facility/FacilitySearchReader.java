package com.fairplay.facility;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 시설 검색(GET /api/facilities)을 시설·공간·슬롯·대기·즐겨찾기 조인으로 읽는다.
 *
 * <p>여러 도메인의 값을 한 번에 읽기만 하므로 도메인마다 Service를 거치지 않고 SQL로 조인한다 ({@code MyWaitlistReader}와 같은
 * 모양). 시설마다 따로 세지 않고(N+1) 시설·요약을 한 문장, 종목 목록을 한 문장으로 읽는다.
 */
@Component
class FacilitySearchReader {

  /**
   * 시설과 고른 날짜의 요약을 한 문장으로 읽는다.
   *
   * <ul>
   *   <li>요약에 세는 슬롯: 슬롯·공간이 ACTIVE이고 아직 시작하지 않았고(start_at > NOW(6), {@code
   *       SlotRepository.countOpen}과 같은 식) 날짜가 :date(없으면 DB 오늘)인 슬롯. :sport가 있으면 그 종목 공간의 슬롯만
   *   <li>availableSlotCount: 그중 remaining > 0인 슬롯 수. 대기 행과 조인해 슬롯이 여러 줄이 되므로 DISTINCT로 센다
   *   <li>waitingCount: 그 슬롯들의 WAITING·OFFERED 대기 수 합
   *   <li>슬롯이 없는 시설도 0/0으로 포함하고, ACTIVE 공간이 없는(:sport가 있으면 그 종목 ACTIVE 공간이 없는) 시설은 뺀다
   *   <li>:q는 이스케이프한 {@code %검색어%}. 시설 이름·자치구·ACTIVE 공간 종목 중 하나에 맞으면 된다. :sport와는 AND다
   *   <li>favorite: 본인 ACTIVE 즐겨찾기. uk_favorite_user_facility 때문에 시설마다 많아야 1행이라 줄이 늘지 않는다.
   *       비로그인(:userId NULL)이면 맞는 행이 없어 false다
   * </ul>
   *
   * <p>LIKE의 이스케이프 문자는 {@code \}다 (SQL 문자열 {@code '\\'}).
   */
  private static final String SELECT_SUMMARY_SQL =
      """
      SELECT f.id, f.name, f.area_name, f.lat, f.lng,
             COALESCE(summary.available_slot_count, 0) AS available_slot_count,
             COALESCE(summary.waiting_count, 0) AS waiting_count,
             fv.id IS NOT NULL AS favorite
      FROM facility f
      LEFT JOIN (
          SELECT sp.facility_id,
                 COUNT(DISTINCT CASE WHEN s.remaining > 0 THEN s.id END) AS available_slot_count,
                 COUNT(w.id) AS waiting_count
          FROM slot s
          JOIN space sp ON sp.id = s.space_id
          LEFT JOIN waitlist w ON w.slot_id = s.id AND w.status IN ('WAITING', 'OFFERED')
          WHERE s.slot_date = COALESCE(:date, CURDATE())
            AND s.status = 'ACTIVE'
            AND s.start_at > NOW(6)
            AND sp.status = 'ACTIVE'
            AND (:sport IS NULL OR sp.sport = :sport)
          GROUP BY sp.facility_id
      ) summary ON summary.facility_id = f.id
      LEFT JOIN favorite fv
             ON fv.facility_id = f.id AND fv.user_id = :userId AND fv.status = 'ACTIVE'
      WHERE f.status = 'ACTIVE'
        AND EXISTS (SELECT 1 FROM space a
                    WHERE a.facility_id = f.id AND a.status = 'ACTIVE'
                      AND (:sport IS NULL OR a.sport = :sport))
        AND (:q IS NULL
             OR f.name LIKE :q ESCAPE '\\\\'
             OR f.area_name LIKE :q ESCAPE '\\\\'
             OR EXISTS (SELECT 1 FROM space b
                        WHERE b.facility_id = f.id AND b.status = 'ACTIVE'
                          AND b.sport LIKE :q ESCAPE '\\\\'))
      ORDER BY f.id
      """;

  /** 시설마다 ACTIVE 공간의 종목. 같은 종목은 한 번, 순서는 그 종목의 가장 앞 공간 번호 순이다. */
  private static final String SELECT_SPORTS_SQL =
      """
      SELECT facility_id, sport
      FROM space
      WHERE facility_id IN (:facilityIds) AND status = 'ACTIVE'
      GROUP BY facility_id, sport
      ORDER BY facility_id, MIN(space_no), sport
      """;

  private final NamedParameterJdbcTemplate jdbcTemplate;

  FacilitySearchReader(NamedParameterJdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  /**
   * 조건은 null이면 쓰지 않는다. likePattern은 이미 이스케이프하고 %로 감싼 값이다.
   *
   * @param date null이면 DB의 오늘(CURDATE())
   * @param userId null이면 비로그인
   */
  List<Row> findSummaries(String likePattern, String sport, LocalDate date, Long userId) {
    MapSqlParameterSource params =
        new MapSqlParameterSource()
            .addValue("q", likePattern, Types.VARCHAR)
            .addValue("sport", sport, Types.VARCHAR)
            .addValue("date", date, Types.DATE)
            .addValue("userId", userId, Types.BIGINT);
    return jdbcTemplate.query(SELECT_SUMMARY_SQL, params, (rs, rowNum) -> toRow(rs));
  }

  /** 시설 id마다 종목 목록. ACTIVE 공간이 없는 시설은 키가 없다. */
  Map<Long, List<String>> findSports(Collection<Long> facilityIds) {
    Map<Long, List<String>> sports = new LinkedHashMap<>();
    if (facilityIds.isEmpty()) {
      return sports;
    }
    jdbcTemplate.query(
        SELECT_SPORTS_SQL,
        new MapSqlParameterSource("facilityIds", facilityIds),
        (RowCallbackHandler)
            rs ->
                sports
                    .computeIfAbsent(rs.getLong("facility_id"), id -> new ArrayList<>())
                    .add(rs.getString("sport")));
    return sports;
  }

  private static Row toRow(ResultSet rs) throws SQLException {
    return new Row(
        rs.getLong("id"),
        rs.getString("name"),
        rs.getString("area_name"),
        rs.getBigDecimal("lat").doubleValue(),
        rs.getBigDecimal("lng").doubleValue(),
        rs.getInt("available_slot_count"),
        rs.getInt("waiting_count"),
        rs.getBoolean("favorite"));
  }

  record Row(
      Long facilityId,
      String name,
      String areaName,
      double lat,
      double lng,
      int availableSlotCount,
      int waitingCount,
      boolean favorite) {}
}
