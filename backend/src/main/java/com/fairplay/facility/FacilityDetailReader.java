package com.fairplay.facility;

import com.fairplay.facility.dto.SpaceResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 시설 상세(GET /api/facilities/{facilityId})를 시설·공간·슬롯·즐겨찾기 조인으로 읽는다.
 *
 * <p>{@link FacilitySearchReader}와 같은 이유로 JPA 엔티티 없이 SQL로 읽는다 (슬롯 집계·즐겨찾기 조인, close_time
 * '24:00:00', info_json). 공간 목록은 슬롯 목록(#33)도 쓰도록 {@link #findSpaces} 한 메서드로 둔다.
 */
@Component
class FacilityDetailReader {

  /**
   * ACTIVE 시설 하나와 오늘 운영 요약·즐겨찾기를 한 문장으로 읽는다. HIDDEN이거나 없으면 0행이다.
   *
   * <ul>
   *   <li>오늘 요약: DB 오늘(CURDATE())의 ACTIVE 공간 ACTIVE 슬롯 MIN(start_at)·MAX(end_at)·MIN(price). 지난 슬롯과
   *       마감 슬롯도 센다. 그런 슬롯이 없으면 셋 다 NULL
   *   <li>끝 시각이 다음 날 00:00이면 "24:00"으로 내린다 (DATE_FORMAT은 "00:00"을 준다)
   *   <li>favorite: 본인 ACTIVE 즐겨찾기. uk_favorite_user_facility 때문에 많아야 1행. 비로그인(:userId NULL)이면 false
   * </ul>
   */
  private static final String SELECT_DETAIL_SQL =
      """
      SELECT f.id, f.name, f.area_name, f.lat, f.lng, f.phone, f.image_path, f.pay_type,
             f.target_info, f.info_json, f.source_url, f.source_updated_at,
             DATE_FORMAT(today.open_at, '%H:%i') AS today_open_time,
             CASE WHEN today.close_at = TIMESTAMP(CURDATE() + INTERVAL 1 DAY) THEN '24:00'
                  ELSE DATE_FORMAT(today.close_at, '%H:%i') END AS today_close_time,
             today.min_price,
             fv.id IS NOT NULL AS favorite
      FROM facility f
      LEFT JOIN (
          SELECT sp.facility_id,
                 MIN(s.start_at) AS open_at,
                 MAX(s.end_at) AS close_at,
                 MIN(s.price) AS min_price
          FROM slot s
          JOIN space sp ON sp.id = s.space_id
          WHERE sp.facility_id = :facilityId
            AND sp.status = 'ACTIVE'
            AND s.status = 'ACTIVE'
            AND s.slot_date = CURDATE()
          GROUP BY sp.facility_id
      ) today ON today.facility_id = f.id
      LEFT JOIN favorite fv
             ON fv.facility_id = f.id AND fv.user_id = :userId AND fv.status = 'ACTIVE'
      WHERE f.id = :facilityId
        AND f.status = 'ACTIVE'
      """;

  private static final String SELECT_SPACES_SQL =
      """
      SELECT id, space_no, name, sport
      FROM space
      WHERE facility_id = :facilityId AND status = 'ACTIVE'
      ORDER BY space_no
      """;

  private final NamedParameterJdbcTemplate jdbcTemplate;
  private final ObjectMapper objectMapper;

  FacilityDetailReader(NamedParameterJdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
    this.jdbcTemplate = jdbcTemplate;
    this.objectMapper = objectMapper;
  }

  /**
   * @param userId null이면 비로그인
   * @return ACTIVE 시설이 아니면 empty
   */
  Optional<Row> findDetail(Long facilityId, Long userId) {
    MapSqlParameterSource params =
        new MapSqlParameterSource()
            .addValue("facilityId", facilityId, Types.BIGINT)
            .addValue("userId", userId, Types.BIGINT);
    return jdbcTemplate.query(SELECT_DETAIL_SQL, params, (rs, rowNum) -> toRow(rs)).stream()
        .findFirst();
  }

  /** 시설의 ACTIVE 공간을 공간 번호 순으로. 없으면 빈 목록이다. 시설 상태는 보지 않는다. */
  List<SpaceResponse> findSpaces(Long facilityId) {
    return jdbcTemplate.query(
        SELECT_SPACES_SQL,
        new MapSqlParameterSource("facilityId", facilityId),
        (rs, rowNum) ->
            new SpaceResponse(
                rs.getLong("id"),
                rs.getInt("space_no"),
                rs.getString("name"),
                rs.getString("sport")));
  }

  private Row toRow(ResultSet rs) throws SQLException {
    return new Row(
        rs.getLong("id"),
        rs.getString("name"),
        rs.getString("area_name"),
        rs.getBigDecimal("lat").doubleValue(),
        rs.getBigDecimal("lng").doubleValue(),
        rs.getString("phone"),
        rs.getString("image_path"),
        rs.getString("pay_type"),
        rs.getString("target_info"),
        rs.getString("today_open_time"),
        rs.getString("today_close_time"),
        rs.getObject("min_price", Integer.class),
        rs.getBoolean("favorite"),
        readInfo(rs.getString("info_json")),
        rs.getString("source_url"),
        rs.getObject("source_updated_at", LocalDate.class));
  }

  /** info_json이 NULL이면 빈 객체. 시드가 넣은 JSON이라 읽지 못하면 데이터 오류로 본다. */
  private JsonNode readInfo(String infoJson) {
    if (infoJson == null) {
      return objectMapper.createObjectNode();
    }
    try {
      return objectMapper.readTree(infoJson);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("facility.info_json을 읽지 못했어요", e);
    }
  }

  record Row(
      Long facilityId,
      String name,
      String areaName,
      double lat,
      double lng,
      String phone,
      String imagePath,
      String payType,
      String targetInfo,
      String todayOpenTime,
      String todayCloseTime,
      Integer minPrice,
      boolean favorite,
      JsonNode info,
      String sourceUrl,
      LocalDate sourceUpdatedAt) {}
}
