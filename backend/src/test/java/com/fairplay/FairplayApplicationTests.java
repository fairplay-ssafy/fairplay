package com.fairplay;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class FairplayApplicationTests {

  @Autowired JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("앱이 뜨면 Flyway가 ERD V2 테이블 14개를 만든다")
  void contextLoadsAndMigratesSchema() {
    Integer tableCount =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name <> 'flyway_schema_history'",
            Integer.class);

    assertThat(tableCount).isEqualTo(14);
  }
}
