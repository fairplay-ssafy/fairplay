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
   *   <li>검색어 조건은 {@code %s} 자리에 단어마다 {@link #KEYWORD_CONDITION} 한 블록씩 AND로 넣는다. :q0, :q1 …은 이스케이프한
   *       {@code %단어%}이고, 단어마다 시설 이름·자치구·ACTIVE 공간 종목 중 하나에 맞으면 된다. 단어가 없으면 조건이 없다. :sport와는
   *       AND다
   *   <li>favorite: 본인 ACTIVE 즐겨찾기. uk_favorite_user_facility 때문에 시설마다 많아야 1행이라 줄이 늘지 않는다.
   *       비로그인(:userId NULL)이면 맞는 행이 없어 false다
   *   <li>:timeFrom·:timeTo: 시작 시각이 timeFrom 이상 timeTo 미만인 슬롯만 요약에 센다. 요약 서브쿼리 안에 있어 빈자리·대기 수에
   *       함께 적용되고 시설은 거르지 않는다
   *   <li>:available이 참이면 availableSlotCount가 0보다 큰 시설만
   *   <li>:favoriteOnly가 참이면 위 favorite이 true인 시설만
   *   <li>distance_m: (:lng, :lat)에서의 거리(m). :radiusKm는 반올림하지 않은 거리와 비교한다. 정렬은 거리, 같으면 시설 id
   * </ul>
   *
   * <p>LIKE의 이스케이프 문자는 {@code \}다 (SQL 문자열 {@code '\\'}).
   */
  private static final String SELECT_SUMMARY_SQL =
      """
      SELECT f.id, f.name, f.area_name, f.lat, f.lng, f.image_path,
             COALESCE(summary.available_slot_count, 0) AS available_slot_count,
             COALESCE(summary.waiting_count, 0) AS waiting_count,
             fv.id IS NOT NULL AS favorite,
             ST_Distance_Sphere(POINT(f.lng, f.lat), POINT(:lng, :lat)) AS distance_m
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
            AND (:timeFrom IS NULL OR TIME(s.start_at) >= CAST(:timeFrom AS TIME))
            AND (:timeTo IS NULL OR TIME(s.start_at) < CAST(:timeTo AS TIME))
          GROUP BY sp.facility_id
      ) summary ON summary.facility_id = f.id
      LEFT JOIN favorite fv
             ON fv.facility_id = f.id AND fv.user_id = :userId AND fv.status = 'ACTIVE'
      WHERE f.status = 'ACTIVE'
        AND EXISTS (SELECT 1 FROM space a
                    WHERE a.facility_id = f.id AND a.status = 'ACTIVE'
                      AND (:sport IS NULL OR a.sport = :sport))
        %s
        AND (:available = FALSE OR summary.available_slot_count > 0)
        AND (:favoriteOnly = FALSE OR fv.id IS NOT NULL)
        AND (:radiusKm IS NULL
             OR ST_Distance_Sphere(POINT(f.lng, f.lat), POINT(:lng, :lat)) / 1000 <= :radiusKm)
      ORDER BY distance_m, f.id
      """;

  /**
   * 검색어 단어 하나의 조건. {@code %1$s}는 코드가 만든 파라미터 이름(q0, q1 …)이고, 사용자 값은 그 이름에 바인딩한다.
   */
  private static final String KEYWORD_CONDITION =
      """
      AND (f.name LIKE :%1$s ESCAPE '\\\\'
             OR f.area_name LIKE :%1$s ESCAPE '\\\\'
             OR EXISTS (SELECT 1 FROM space b
                        WHERE b.facility_id = f.id AND b.status = 'ACTIVE'
                          AND b.sport LIKE :%1$s ESCAPE '\\\\'))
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

  List<Row> findSummaries(Condition condition) {
    MapSqlParameterSource params =
        new MapSqlParameterSource()
            .addValue("sport", condition.sport(), Types.VARCHAR)
            .addValue("date", condition.date(), Types.DATE)
            .addValue("available", condition.available(), Types.BOOLEAN)
            .addValue("timeFrom", condition.timeFrom(), Types.VARCHAR)
            .addValue("timeTo", condition.timeTo(), Types.VARCHAR)
            .addValue("lat", condition.lat(), Types.DOUBLE)
            .addValue("lng", condition.lng(), Types.DOUBLE)
            .addValue("radiusKm", condition.radiusKm(), Types.DOUBLE)
            .addValue("favoriteOnly", condition.favoriteOnly(), Types.BOOLEAN)
            .addValue("userId", condition.userId(), Types.BIGINT);
    StringBuilder keywordConditions = new StringBuilder();
    List<String> likePatterns = condition.likePatterns();
    for (int i = 0; i < likePatterns.size(); i++) {
      String name = "q" + i;
      keywordConditions.append(KEYWORD_CONDITION.formatted(name));
      params.addValue(name, likePatterns.get(i), Types.VARCHAR);
    }
    String sql = SELECT_SUMMARY_SQL.formatted(keywordConditions);
    return jdbcTemplate.query(sql, params, (rs, rowNum) -> toRow(rs));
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
        rs.getBoolean("favorite"),
        rs.getDouble("distance_m"),
        rs.getString("image_path"));
  }

  /**
   * 검색 조건. available·lat·lng·favoriteOnly 말고는 null이면 쓰지 않는다.
   *
   * @param likePatterns 단어마다 이미 이스케이프하고 %로 감싼 값. 비면 검색어 조건이 없다
   * @param date null이면 DB의 오늘(CURDATE())
   * @param timeFrom "HH:mm"
   * @param timeTo "HH:mm" 또는 "24:00"
   * @param userId null이면 비로그인
   */
  record Condition(
      List<String> likePatterns,
      String sport,
      LocalDate date,
      boolean available,
      String timeFrom,
      String timeTo,
      double lat,
      double lng,
      Double radiusKm,
      boolean favoriteOnly,
      Long userId) {

    Condition {
      likePatterns = List.copyOf(likePatterns);
    }
  }

  record Row(
      Long facilityId,
      String name,
      String areaName,
      double lat,
      double lng,
      int availableSlotCount,
      int waitingCount,
      boolean favorite,
      double distanceMeters,
      String imagePath) {}

  /** 예약 공간이 있는 종목. */
  List<String> findAllSports() {
    return jdbcTemplate.queryForList(
        "SELECT DISTINCT sport FROM space WHERE status = 'ACTIVE' ORDER BY sport",
        Map.of(),
        String.class);
  }
}
