package com.fairplay.facility;

import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** 이용 규정 Q&A에 필요한 시설의 전화번호와 안내문 원문을 읽는다. */
@Component
class RuleFacilityReader {

  private static final String SELECT_SQL =
      "SELECT phone, notice_text FROM facility WHERE id = :facilityId AND status = 'ACTIVE'";

  private final NamedParameterJdbcTemplate jdbcTemplate;

  RuleFacilityReader(NamedParameterJdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  /** 없거나 숨긴(HIDDEN) 시설이면 비어 있다. */
  Optional<Row> find(Long facilityId) {
    return jdbcTemplate
        .query(
            SELECT_SQL,
            Map.of("facilityId", facilityId),
            (rs, rowNum) -> new Row(rs.getString("phone"), rs.getString("notice_text")))
        .stream()
        .findFirst();
  }

  record Row(String phone, String noticeText) {}
}
