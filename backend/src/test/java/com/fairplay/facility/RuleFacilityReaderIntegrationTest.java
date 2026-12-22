package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class RuleFacilityReaderIntegrationTest {

  @Autowired RuleFacilityReader reader;
  @Autowired JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("ACTIVE 시설의 전화번호와 안내문을 읽고, 값이 없으면 null이다")
  void readsActiveFacility() {
    long withNotice = insert("rule-reader-1", "02-000-0000", "안내문 원문", "ACTIVE");
    long empty = insert("rule-reader-2", null, null, "ACTIVE");

    assertThat(reader.find(withNotice))
        .contains(new RuleFacilityReader.Row("02-000-0000", "안내문 원문"));
    assertThat(reader.find(empty)).contains(new RuleFacilityReader.Row(null, null));
  }

  @Test
  @DisplayName("없거나 HIDDEN인 시설은 비어 있다")
  void hidesUnknownFacility() {
    long hidden = insert("rule-reader-3", null, "안내문", "HIDDEN");

    assertThat(reader.find(hidden)).isEmpty();
    assertThat(reader.find(-1L)).isEmpty();
  }

  private long insert(String sourceKey, String phone, String notice, String status) {
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, phone, pay_type,"
            + " notice_text, source_updated_at, status)"
            + " VALUES (?, '규정 시설', '성동구', 37.5, 127.0, ?, 'FREE', ?, '2026-12-01', ?)",
        sourceKey,
        phone,
        notice,
        status);
    return jdbcTemplate.queryForObject(
        "SELECT id FROM facility WHERE source_key = ?", Long.class, sourceKey);
  }
}
